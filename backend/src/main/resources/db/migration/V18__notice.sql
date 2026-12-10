-- B13 알림: 팀에서 일어난 일 한 줄. 이름은 볼 때 다시 읽는다(나간 사람 이름은 가림), 값은 그때 값을 남긴다
create table notice (
    id          bigserial primary key,
    team_id     bigint not null references team(id) on delete cascade,
    kind        text not null check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED')),
    member_id   bigint references team_member(id) on delete cascade, -- 대상(들어온 사람, 확인한 사람)
    actor_id    bigint references team_member(id) on delete set null, -- 한 사람: 이 사람에게는 안 보인다
    decision_id bigint references decision(id) on delete cascade,
    value       text,
    decisions   int,
    todos       int,
    created_at  timestamptz not null default clock_timestamp()
);
create index notice_team_id on notice(team_id, id desc);
-- 읽음은 마지막으로 본 알림 id(시각은 트랜잭션이 늦게 끝나면 거꾸로 설 수 있어서)
alter table app_user add column notice_seen_id bigint not null default 0;
