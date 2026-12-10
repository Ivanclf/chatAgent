-- 登录失败计数：INCR 与 EXPIRE 必须一次原子执行。
--
-- 分两步走（先 INCR 再 EXPIRE）会留下一个窗口：两步之间进程被 kill 或连接断开，
-- 键上只有计数、没有 TTL。若此时计数已到阈值，账号就被永久锁定——代码里的
-- 「下次失败再补 TTL」救不了它，因为没有下次。这里把判断也放进脚本，
-- 顺带治好历史遗留的无 TTL 脏键。
--
-- KEYS[1] = auth:fail:{username}
-- ARGV[1] = 窗口秒数
-- 返回    = 本次失败之后的累计次数

local count = redis.call('INCR', KEYS[1])

-- TTL 返回 -1 表示键存在但没有过期时间（首次 INCR 的产物，或历史脏数据）。
-- 只有「没有 TTL」时才补，已有 TTL 的键不动：窗口从第一次失败开始计时，
-- 不能每失败一次就顺延，否则持续爆破会把自己锁到永远。
if redis.call('TTL', KEYS[1]) < 0 then
  redis.call('EXPIRE', KEYS[1], ARGV[1])
end

return count
