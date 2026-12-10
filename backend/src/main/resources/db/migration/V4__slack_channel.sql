-- 슬랙 채널별로 어디까지 가져왔는지(슬랙 ts, 다음 가져오기의 oldest)
create table slack_channel (
    team_id    bigint not null references team(id) on delete cascade,
    channel_id text not null,
    last_ts    text not null,
    primary key (team_id, channel_id)
);
