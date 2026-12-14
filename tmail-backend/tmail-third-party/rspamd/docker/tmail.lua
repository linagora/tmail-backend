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
}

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

  -- Rspamd lower cases the recipient it keys the statistics with
  local key = settings.bayes_key_prefix .. user:lower()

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
  },
}
