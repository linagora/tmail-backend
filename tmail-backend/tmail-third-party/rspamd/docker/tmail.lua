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
  - POST /plugins/tmail/bayes_delete?user=<user>&cursor=<cursor>&pending=<pending>&server=<server>: deletes the
    per user Bayes of <user>, on every Redis server of the classifier: during an outage of the server of <user>,
    Rspamd learns on another one. It answers 503 when one cannot be reached.
  - POST /plugins/tmail/bayes_rename?user=<user>&new_user=<new user>&cursor=<cursor>&pending=<pending>: merges
    the per user Bayes of <user> into the one of <new user>. Answers 501 when the Bayes is sharded over several
    Redis servers and the two users are on different ones.

  The tokens of a user (RS<user>_<token>) are not indexed: the last two SCAN the keys, a slice per call so that
  Redis is never blocked long. Call them with cursor=0, then with the cursor, pending key and server they return,
  until the cursor is 0 again. Both are idempotent. A whole run SCANs the whole database, whatever the size of the
  Bayes of the user. With store_tokens, the sorted set RS<user>_z is then deleted or merged, a slice per call too:
  the cursor is then `index`. A deletion goes from a Redis server to the next with the cursor `next` and the server
  to process. A rename continuation answers 503 when the Redis server of the user is no longer the one that gave
  the cursor (sharded Bayes): it must not resume elsewhere. A rename only handles the server of <user>: what Rspamd
  learnt on another one during an outage stays under <user>.

  RS<user> stands for the key pattern of the classifier (its prefix option, %s%l%r by default) expanded for <user>.
  The routes answer 500 when the classifier cannot be followed: a pattern that does not key the user by %r, a
  pattern with %l while the statfiles are labelled, a per_user script, or statfiles on different Redis servers.
]]

if confighelp then
  return
end

local N = 'tmail'

local rspamd_logger = require "rspamd_logger"
local lua_redis = require "lua_redis"
local rspamd_redis = require "rspamd_redis"
local lua_util = require "lua_util"

local settings = {
  -- What %s expands to in the key pattern of the per user statistics, `%s%l%r` by default, without label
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
-- Once the tokens are done, the sorted set of the stored tokens (store_tokens) is processed, a slice per call: the
-- cursor is then INDEX_CURSOR, which SCAN never answers.
local INDEX_CURSOR = 'index'
local slice_lua = [[
local INDEX_CURSOR = ']] .. INDEX_CURSOR .. [['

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
  -- The pending key comes from the caller: it may be out of the keys SCAN matches
  if string.sub(key, 1, #stats + 1) ~= stats .. '_' then
    return false
  end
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

-- Runs a slice of the tokens, then of the index: process_index(index key, max) processes up to max members of the
-- index, and answers how many keys it processed and whether members remain
local function slices(process, process_index)
  local stats, cursor, max = ARGV[1], ARGV[2], tonumber(ARGV[6])
  local index = stats .. '_z'
  if cursor ~= INDEX_CURSOR then
    local result = slice(1, process)
    if result[1] == '0' and redis.call('EXISTS', index) == 1 then
      result[1] = INDEX_CURSOR
    end
    return result
  end
  local processed, remaining = process_index(index, max)
  return { remaining and INDEX_CURSOR or '0', processed, '' }
end
]]

-- Deletes the statistics of a user and the sorted set of its stored tokens, then a slice of its tokens.
-- ARGV: the slice arguments.
local delete_script = slice_lua .. [[
local stats = ARGV[1]
local deleted = redis.call('DEL', stats)
for _, symbol in ipairs(symbols(1)) do
  redis.call('SREM', symbol .. '_keys', stats)
end
local result = slices(function(key)
  return redis.call('DEL', key)
end, function(index, max)
  redis.call('ZREMRANGEBYRANK', index, 0, max - 1)
  if redis.call('EXISTS', index) == 1 then
    return 0, true
  end
  return 1, false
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

-- Computed first, then written by one HSET: a failure leaves both keys untouched, so that a retry counts once.
-- A key moved to an absent one keeps its expiry (bayes_expiry): merged into an existing one, it takes its expiry.
local function merge(from, to)
  local fields = redis.call('HGETALL', from)
  if #fields == 0 then
    return 0
  end
  local ttl = 0
  if redis.call('EXISTS', to) == 0 then
    ttl = redis.call('PTTL', from)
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
    if ttl > 0 then
      redis.call('PEXPIRE', to, ttl)
    end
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
-- With store_tokens, <stats>_z scores the token keys of the user: its members are renamed along with the tokens.
-- Each member is removed right after being counted, so that a retry counts it once.
local result = slices(function(key)
  return merge(key, new_stats .. string.sub(key, #old_stats + 1))
end, function(index, max)
  local entries = redis.call('ZRANGE', index, 0, max - 1, 'WITHSCORES')
  for i = 1, #entries, 2 do
    redis.call('ZINCRBY', new_stats .. '_z', entries[i + 1], new_stats .. string.sub(entries[i], #old_stats + 1))
    redis.call('ZREM', index, entries[i])
  end
  if redis.call('EXISTS', index) == 1 then
    return 0, true
  end
  return 1, false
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

-- Expands a statistics key pattern like Rspamd does (rspamd_redis_expand_object): %s is the prefix, %l the label,
-- %r the recipient, which Rspamd lower cases, %u the authenticated sender, %% a percent sign. A d right after a
-- variable is a modifier that Rspamd drops; another character after a percent sign stands for itself.
-- `values` gives the expansion of each variable; the variables met are returned too.
local function expand_pattern(pattern, values)
  local expanded, met = {}, {}
  local state = 'char'
  local i = 1
  while i <= #pattern do
    local c = string.sub(pattern, i, i)
    if state == 'char' then
      if c == '%' then
        state = 'percent'
      else
        table.insert(expanded, c)
      end
      i = i + 1
    elseif state == 'percent' then
      if c == '%' then
        table.insert(expanded, '%')
        state = 'char'
      elseif values[c] ~= nil then
        met[c] = true
        table.insert(expanded, values[c])
        state = 'modifier'
      else
        table.insert(expanded, c)
        state = 'char'
      end
      i = i + 1
    else
      -- A modifier is consumed, another character is read again as a plain one
      state = 'char'
      if c == 'd' then
        i = i + 1
      end
    end
  end
  return table.concat(expanded), met
end

local function stats_key(user)
  return (expand_pattern(classifier.key_pattern,
      { s = settings.bayes_key_prefix, l = '', r = user:lower(), u = '' }))
end

local function pattern_variables(pattern)
  local _, met = expand_pattern(pattern, { s = '', l = '', r = '', u = '' })
  return met
end

-- The cursor of a deletion moving to the next Redis server of the classifier
local NEXT_SERVER_CURSOR = 'next'

local function server_of(key)
  local servers = redis_params.write_servers
  if not servers then
    return ''
  end
  local upstream = servers:get_upstream_by_hash(key)
  return upstream and upstream:get_name() or ''
end

-- A continuation must run on the server that gave its cursor: on another one, SCAN would miss the remaining keys
local function moved_server(conn, key, req_params)
  local cursor, server = req_params.cursor or '0', req_params.server or ''
  if cursor ~= '0' and server ~= '' and server ~= server_of(key) then
    conn:send_error(503, 'the Redis server of the Bayes of the user changed: ' .. server .. ' is unavailable')
    return true
  end
  return false
end

-- The Redis servers of the classifier, in a stable order
local function shards()
  local list = {}
  local servers = redis_params.write_servers
  if servers then
    for _, upstream in ipairs(servers:all_upstreams()) do
      table.insert(list, upstream)
    end
    table.sort(list, function(a, b)
      return a:get_name() < b:get_name()
    end)
  end
  return list
end

-- EVAL on the given Redis server, rather than on the one Rspamd hashes the key to: as lua_redis does otherwise
local function eval_on(task, upstream, key, eval_args, callback)
  if not upstream then
    return lua_redis.redis_make_request(task, redis_params, key, true, callback, 'EVAL', eval_args)
  end
  local addr = upstream:get_addr()
  if not addr then
    return false
  end
  local options = {
    task = task,
    callback = function(err, data)
      if err then
        upstream:fail()
      else
        upstream:ok()
      end
      callback(err, data)
    end,
    host = addr,
    timeout = redis_params.timeout,
    cmd = 'EVAL',
    args = eval_args,
  }
  -- rspamd_redis takes the credentials and the database one by one, as lua_redis passes them
  if redis_params.username then
    options.username = redis_params.username
  end
  if redis_params.password then
    options.password = redis_params.password
  end
  if redis_params.db then
    options.dbname = redis_params.db
  end
  local ret = rspamd_redis.make_request(options)
  if not ret then
    upstream:fail()
  end
  return ret
end

-- Runs a slice of script, on shard.upstream when given (then followed by shard.next, the name of the next server)
local function run_slice(task, conn, script, args, counter, trailing, shard)
  local function eval_cb(err, data)
    if err or type(data) ~= 'table' then
      rspamd_logger.errx(task, 'cannot update the Bayes statistics: %s', err)
      conn:send_error(503, 'cannot update the Bayes statistics: ' .. tostring(err))
      return
    end
    local cursor, pending = tostring(data[1]), tostring(data[3] or '')
    local server = shard and shard.upstream:get_name() or server_of(args[1])
    if shard and cursor == '0' and shard.next then
      -- This server is done: the next one starts from its first key
      cursor, pending, server = NEXT_SERVER_CURSOR, '', shard.next
    end
    conn:send_ucl({
      cursor = cursor,
      [counter] = tonumber(data[2]) or 0,
      pending = pending,
      server = server,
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

  if not eval_on(task, shard and shard.upstream, args[1], eval_args, eval_cb) then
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
  if classifier.unsupported then
    conn:send_error(500, classifier.unsupported)
    return nil
  end
  return value
end

-- Rspamd writes the Bayes of a user on the Redis server it hashes the user to among the available ones: during an outage,
-- on another one. The deletion therefore runs on every server of the classifier, one after the other, and fails when one
-- cannot be reached rather than reporting a deletion that left data behind.
local function handle_bayes_delete(task, conn, req_params)
  local user = checked_user(conn, req_params.user)
  if not user then
    return
  end
  local stats = stats_key(user)
  local cursor, pending, server = req_params.cursor or '0', req_params.pending or '', req_params.server or ''
  local list = shards()
  if #list == 0 then
    run_slice(task, conn, delete_script, { stats, cursor, pending }, 'deleted')
    return
  end
  local index = 1
  if server ~= '' then
    index = nil
    for i, upstream in ipairs(list) do
      if upstream:get_name() == server then
        index = i
      end
    end
    if not index then
      conn:send_error(503, 'the Redis server ' .. server .. ' is no longer a server of the Bayes')
      return
    end
  end
  if cursor == NEXT_SERVER_CURSOR then
    cursor = '0'
  end
  run_slice(task, conn, delete_script, { stats, cursor, pending }, 'deleted', nil,
      { upstream = list[index], next = list[index + 1] and list[index + 1]:get_name() })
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
  if moved_server(conn, old_stats, req_params) then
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
  local user = checked_user(conn, req_params.user)
  if not user then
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
-- Like Rspamd, users_enabled is an alias read only when per_user is absent
local per_user = bayes.per_user
if per_user == nil then
  per_user = bayes.users_enabled
end
-- A string is a script returning the user of a message: Rspamd keys its Bayes by what the script answers, which the
-- plugin cannot tell from a username
classifier.per_user = per_user == true or type(per_user) == 'string'
if type(per_user) == 'string' then
  classifier.unsupported = 'per_user is a script: the plugin cannot tell the Bayes of a user'
end
classifier.min_learns = tonumber(bayes.min_learns)
classifier.key_pattern = type(bayes.prefix) == 'string' and bayes.prefix or '%s%l%r'
local variables = pattern_variables(classifier.key_pattern)
if not variables.r or variables.u then
  classifier.unsupported = 'the Bayes key prefix ' .. classifier.key_pattern .. ' does not key the statistics by recipient'
end

-- The statfiles keep the statistics keys of their users in <symbol>_keys sets
local statfiles = bayes.statfile or {}
if statfiles.symbol then
  statfiles = { statfiles }
end
for _, statfile in ipairs(statfiles) do
  if type(statfile) == 'table' and statfile.symbol then
    table.insert(statfile_symbols, statfile.symbol)
  end
  -- Each labelled statfile then has its own statistics key: the plugin follows a single one
  if variables.l and type(statfile) == 'table' and type(statfile.label) == 'string' and statfile.label ~= '' then
    classifier.unsupported = 'the Bayes key prefix ' .. classifier.key_pattern .. ' holds the labels of the statfiles'
  end
end
if #statfile_symbols == 0 then
  statfile_symbols = { 'BAYES_SPAM', 'BAYES_HAM' }
end

local function load_redis_params(options)
  if type(options) ~= 'table' then
    return nil
  end
  return lua_redis.try_load_redis_servers(options, rspamd_config, true)
end

-- The Redis servers of the classifier for a statfile, with the precedence of lua_bayes_redis: the redis block of the
-- statfile, its top level, the classifier backend, redis block and top level, then the global Redis
local function statfile_redis_params(statfile)
  return load_redis_params(statfile.redis)
      or load_redis_params(statfile)
      or load_redis_params(bayes.backend)
      or load_redis_params(bayes.redis)
      or load_redis_params(bayes)
      or load_redis_params(rspamd_config:get_all_opt('redis'))
end

local function server_list(value)
  if type(value) == 'table' then
    return table.concat(value, ',')
  end
  return tostring(value or '')
end

-- What tells apart two Redis connections: not the statfile metadata loaded along with them
local function connection(params)
  return table.concat({ server_list(params.read_servers_str), server_list(params.write_servers_str),
    tostring(params.db or ''), tostring(params.username or ''), tostring(params.password or '') }, '\n')
end

for _, statfile in ipairs(statfiles) do
  if type(statfile) == 'table' then
    local params = statfile_redis_params(statfile)
    if params and redis_params and connection(params) ~= connection(redis_params) then
      classifier.unsupported = 'the Bayes statfiles use different Redis servers'
    end
    redis_params = redis_params or params
  end
end
redis_params = redis_params or lua_redis.parse_redis_server(N, opts)

if classifier.unsupported then
  rspamd_logger.errx(rspamd_config, 'the per user Bayes cannot be read nor changed: %s', classifier.unsupported)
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
