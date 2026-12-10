-- 연결한 시각: 가져오는 중에 해제·재연결되면 옛 가져오기가 새 연결의 위치를 쓰지 않게 비교한다
alter table slack_channel add column connected_at timestamptz not null default clock_timestamp();
alter table discord_channel add column connected_at timestamptz not null default clock_timestamp();
