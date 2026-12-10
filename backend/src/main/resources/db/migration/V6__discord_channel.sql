-- 디스코드 채널별로 어디까지 가져왔는지(메시지 id, 다음 가져오기의 after)
create table discord_channel (
    team_id    bigint not null references team(id) on delete cascade,
    channel_id text not null,
    last_id    bigint not null,
    primary key (team_id, channel_id)
);
