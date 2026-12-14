--[[
  As a subpart of Twake Mail, this file is edited by Linagora.

  https://twake-mail.com/
  https://linagora.com

  This file is subject to The Affero Gnu Public License version 3.
  https://www.gnu.org/licenses/agpl-3.0.en.html

  Controller routes giving Twake Mail the anti-spam state of a user. Each route is served under
  /plugins/tmail/<route> of the controller worker and requires its password.

  - GET /plugins/tmail/bayes?user=<user>: the messages Rspamd learnt for the per user Bayes of <user>,
    read from its Redis statistics (hash RS<user>, fields learns_spam and learns_ham).
  - POST /plugins/tmail/bayes_delete?user=<user>&cursor=<cursor>&pending=<pending>: deletes the per user Bayes
    of <user>.
  - POST /plugins/tmail/bayes_rename?user=<user>&new_user=<new user>&cursor=<cursor>&pending=<pending>: merges
    the per user Bayes of <user> into the one of <new user>. Answers 501 when the Bayes is sharded over several
    Redis servers and the two users are on different ones.

  The tokens of a user (RS<user>_<token>) are not indexed: the last two SCAN the keys, a slice per call so that
  Redis is never blocked long. Call them with cursor=0, then with the cursor and pending key they return, until
  the cursor is 0 again. Both are idempotent. A whole run SCANs the whole database, whatever the size of the
  Bayes of the user.
]]

if confighelp then
  return
end

local N = 'tmail'

local rspamd_logger = require "rspamd_logger"
local lua_redis = require "lua_redis"
local lua_util = require "lua_util"

local settings = {
  -- Redis key of the per user statistics: Rspamd's REDIS_DEFAULT_USERS_OBJECT, `%s%l%r`, without label
  bayes_key_prefix = 'RS',
  -- Per call of bayes_delete and bayes_rename: keys SCAN examines per step, steps, and tokens deleted or merged
  scan_count = 1000,
  scan_steps = 100,
  max_keys = 1000,
}

-- A slice of the tokens of a user, shared by the scripts below. The key SCAN returned last is processed by the
-- next call only, after its SCAN: Kvrocks resumes a cursor from that key and skips a key when it is gone.
-- ARGV of the scripts end with: statistics key, cursor, pending key, scan count, scan steps, max keys, statfile
-- symbols...
local slice_lua = [[
local function glob_escape(value)
  return (string.gsub(value, '([%*%?%[%]\\])', '\\%1'))
end

local function symbols(first)
  local result = {}
  for i = first + 6, #ARGV do
    table.insert(result, ARGV[i])
  end
  return result
end

-- The tokens of a user are RS<user>_<number>: another user may be named <user>_<something>
local function is_token(stats, key)
  if not string.match(string.sub(key, #stats + 2), '^%d+$') then
    return false
  end
  for _, symbol in ipairs(symbols(1)) do
    if redis.call('SISMEMBER', symbol .. '_keys', key) == 1 then
      return false
    end
  end
  return true
end

local function slice(first, process)
  local stats, cursor, pending = ARGV[first], ARGV[first + 1], ARGV[first + 2]
  local count, steps, max = tonumber(ARGV[first + 3]), tonumber(ARGV[first + 4]), tonumber(ARGV[first + 5])
  local pattern = glob_escape(stats) .. '_*'
  local keys = {}
  for _ = 1, steps do
    local res = redis.call('SCAN', cursor, 'MATCH', pattern, 'COUNT', count)
    cursor = res[1]
    for _, key in ipairs(res[2]) do
      table.insert(keys, key)
    end
    if cursor == '0' or #keys >= max then
      break
    end
  end
  local anchor = ''
  if cursor ~= '0' then
    if #keys > 0 then
      anchor = table.remove(keys)
      if pending ~= '' then
        table.insert(keys, pending)
      end
    else
      anchor = pending
    end
  elseif pending ~= '' then
    table.insert(keys, pending)
  end
  local processed = 0
  for _, key in ipairs(keys) do
    if is_token(stats, key) then
      processed = processed + process(key)
    end
  end
  return { cursor, processed, anchor }
end
]]

-- Deletes the statistics of a user, then a slice of its tokens. ARGV: the slice arguments.
local delete_script = slice_lua .. [[
local stats = ARGV[1]
local deleted = redis.call('DEL', stats)
for _, symbol in ipairs(symbols(1)) do
  redis.call('SREM', symbol .. '_keys', stats)
end
local result = slice(1, function(key)
  return redis.call('DEL', key)
end)
result[2] = result[2] + deleted
return result
]]

-- Merges the statistics of a user into those of another, then a slice of its tokens.
-- ARGV: the slice arguments of the old statistics key, then the new statistics key.
local rename_script = slice_lua .. [[
local old_stats, new_stats = ARGV[1], ARGV[#ARGV]
ARGV[#ARGV] = nil

local function add(a, b)
  local x, y = tonumber(a), tonumber(b)
  if not x or not y then
    return b
  end
  local sum = x + y
  if sum == math.floor(sum) and math.abs(sum) < 2^53 then
    return string.format('%d', sum)
  end
  return string.format('%.17g', sum)
end

-- Computed first, then written by one HSET: a failure leaves both keys untouched, so that a retry counts once
local function merge(from, to)
  local fields = redis.call('HGETALL', from)
  if #fields == 0 then
    return 0
  end
  local merged = {}
  for i = 1, #fields, 2 do
    local field, value = fields[i], fields[i + 1]
    local current = redis.call('HGET', to, field)
    if not current then
      merged[#merged + 1], merged[#merged + 2] = field, value
    elseif field ~= 'version' then
      merged[#merged + 1], merged[#merged + 2] = field, add(current, value)
    end
  end
  if #merged > 0 then
    redis.call('HSET', to, unpack(merged))
  end
  redis.call('DEL', from)
  return 1
end

local moved = merge(old_stats, new_stats)
if moved == 1 then
  for _, symbol in ipairs(symbols(1)) do
    redis.call('SREM', symbol .. '_keys', old_stats)
    redis.call('SADD', symbol .. '_keys', new_stats)
  end
end
local result = slice(1, function(key)
  return merge(key, new_stats .. string.sub(key, #old_stats + 1))
end)
result[2] = result[2] + moved
return result
]]

local statfile_symbols = {}

local redis_params
local classifier = {}

-- The Bayes classifier options: `classifier "bayes" { ... }` in statistic.conf
local function bayes_classifier_options()
  local classifiers = rspamd_config:get_all_opt('classifier')
  if type(classifiers) ~= 'table' then
    return nil
  end
  if type(classifiers.bayes) == 'table' then
    return classifiers.bayes
  end
  if type(classifiers[1]) == 'table' then
    return classifiers[1]
  end
  return classifiers
end

local function to_count(value)
  if lua_redis.is_null and lua_redis.is_null(value) then
    return 0
  end
  return tonumber(value) or 0
end

-- Rspamd lower cases the recipient it keys the statistics with
local function stats_key(user)
  return settings.bayes_key_prefix .. user:lower()
end

local function run_slice(task, conn, script, args, counter, trailing)
  local function eval_cb(err, data)
    if err or type(data) ~= 'table' then
      rspamd_logger.errx(task, 'cannot update the Bayes statistics: %s', err)
      conn:send_error(503, 'cannot update the Bayes statistics: ' .. tostring(err))
      return
    end
    conn:send_ucl({
      cursor = tostring(data[1]),
      [counter] = tonumber(data[2]) or 0,
      pending = tostring(data[3] or ''),
    })
  end

  local eval_args = { script, '0' }
  for _, arg in ipairs(args) do
    table.insert(eval_args, arg)
  end
  table.insert(eval_args, tostring(settings.scan_count))
  table.insert(eval_args, tostring(settings.scan_steps))
  table.insert(eval_args, tostring(settings.max_keys))
  for _, symbol in ipairs(statfile_symbols) do
    table.insert(eval_args, symbol)
  end
  for _, arg in ipairs(trailing or {}) do
    table.insert(eval_args, arg)
  end

  if not lua_redis.redis_make_request(task, redis_params, args[1], true, eval_cb, 'EVAL', eval_args) then
    conn:send_error(503, 'cannot reach Redis')
  end
end

local function checked_user(conn, value)
  if not value or value == '' then
    conn:send_error(400, 'missing user')
    return nil
  end
  if not classifier.per_user then
    conn:send_error(409, 'per user Bayes is disabled')
    return nil
  end
  return value
end

local function handle_bayes_delete(task, conn, req_params)
  local user = checked_user(conn, req_params.user)
  if not user then
    return
  end
  local stats = stats_key(user)
  run_slice(task, conn, delete_script, { stats, req_params.cursor or '0', req_params.pending or '' }, 'deleted')
end

-- Rspamd keeps the statistics and the tokens of a user on the Redis server it hashes the statistics key to
local function same_server(old_key, new_key)
  local servers = redis_params.write_servers
  if not servers or #servers:all_upstreams() < 2 then
    return true
  end
  return servers:get_upstream_by_hash(old_key):get_name() == servers:get_upstream_by_hash(new_key):get_name()
end

local function handle_bayes_rename(task, conn, req_params)
  local user = checked_user(conn, req_params.user)
  if not user then
    return
  end
  local new_user = req_params.new_user
  if not new_user or new_user == '' then
    conn:send_error(400, 'missing new_user')
    return
  end
  local old_stats, new_stats = stats_key(user), stats_key(new_user)
  if old_stats == new_stats then
    conn:send_ucl({ cursor = '0', moved = 0, pending = '' })
    return
  end
  if not same_server(old_stats, new_stats) then
    conn:send_error(501, 'the per user Bayes is sharded and the users are on different Redis servers')
    return
  end
  run_slice(task, conn, rename_script, { old_stats, req_params.cursor or '0', req_params.pending or '' }, 'moved',
      { new_stats })
end

local function handle_bayes(task, conn, req_params)
  local user = req_params.user
  if not user or user == '' then
    conn:send_error(400, 'missing user')
    return
  end
  if not classifier.per_user then
    conn:send_error(409, 'per user Bayes is disabled')
    return
  end

  local key = stats_key(user)

  local function hmget_cb(err, data)
    if err then
      rspamd_logger.errx(task, 'cannot read the Bayes statistics of %s: %s', user, err)
      conn:send_error(503, 'cannot read the Bayes statistics: ' .. tostring(err))
      return
    end
    local learns_spam, learns_ham = 0, 0
    if type(data) == 'table' then
      learns_spam = to_count(data[1])
      learns_ham = to_count(data[2])
    end
    conn:send_ucl({
      user = user,
      learns_spam = learns_spam,
      learns_ham = learns_ham,
      min_learns = classifier.min_learns,
    })
  end

  if not lua_redis.redis_make_request(task, redis_params, key, false, hmget_cb,
      'HMGET', { key, 'learns_spam', 'learns_ham' }) then
    conn:send_error(503, 'cannot reach Redis')
  end
end

local opts = rspamd_config:get_all_opt(N) or {}
settings = lua_util.override_defaults(settings, opts)

local bayes = bayes_classifier_options() or {}
classifier.per_user = bayes.per_user == true or bayes.users_enabled == true
classifier.min_learns = tonumber(bayes.min_learns)

-- The statfiles keep the statistics keys of their users in <symbol>_keys sets
local statfiles = bayes.statfile or {}
if statfiles.symbol then
  statfiles = { statfiles }
end
for _, statfile in ipairs(statfiles) do
  if type(statfile) == 'table' and statfile.symbol then
    table.insert(statfile_symbols, statfile.symbol)
  end
end
if #statfile_symbols == 0 then
  statfile_symbols = { 'BAYES_SPAM', 'BAYES_HAM' }
end

-- The Redis servers of the classifier when it sets its own, the ones of this module or the global ones otherwise
if bayes.servers or bayes.read_servers then
  redis_params = lua_redis.try_load_redis_servers(bayes, rspamd_config, true)
end
if not redis_params then
  redis_params = lua_redis.parse_redis_server(N, opts)
end

if not redis_params then
  rspamd_logger.infox(rspamd_config, 'no Redis servers for the Bayes statistics, disabling module')
  lua_util.disable_module(N, 'redis')
  return
end

rspamd_plugins[N] = {
  webui = {
    bayes = {
      handler = handle_bayes,
      enable = false,
      need_task = false,
    },
    bayes_delete = {
      handler = handle_bayes_delete,
      enable = true,
      need_task = false,
    },
    bayes_rename = {
      handler = handle_bayes_rename,
      enable = true,
      need_task = false,
    },
  },
}
