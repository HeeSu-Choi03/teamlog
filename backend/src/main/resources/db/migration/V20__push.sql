-- 웹 푸시: 기기별 구독, 사람별 끈 종류·조용한 시간, 팀별 끄기, 알림별 보냄 표시
create table push_subscription (
    id         bigserial primary key,
    user_id    bigint not null references app_user(id) on delete cascade,
    endpoint   text not null unique,
    p256dh     text not null,
    auth       text not null,
    created_at timestamptz not null default now()
);
create index push_subscription_user on push_subscription(user_id);
alter table app_user add column push_off text[] not null default '{}';
alter table app_user add column push_quiet boolean not null default true;
alter table team_member add column push_muted boolean not null default false;
alter table notice add column pushed boolean not null default false;
update notice set pushed = true; -- 이미 있던 알림은 보내지 않는다
create index notice_unpushed on notice(id) where not pushed;
