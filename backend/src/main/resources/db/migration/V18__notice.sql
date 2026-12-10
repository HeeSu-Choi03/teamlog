-- B13 알림: 팀에서 일어난 일 한 줄. 이름·주제는 볼 때 다시 읽는다(나간 사람 이름, 바뀐 주제)
create table notice (
    id          bigserial primary key,
    team_id     bigint not null references team(id) on delete cascade,
    kind        text not null check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED')),
    member_id   bigint references team_member(id) on delete cascade,
    decision_id bigint references decision(id) on delete cascade,
    decisions   int,
    todos       int,
    created_at  timestamptz not null default now()
);
create index notice_team_time on notice(team_id, created_at desc);
alter table app_user add column notice_seen_at timestamptz;
