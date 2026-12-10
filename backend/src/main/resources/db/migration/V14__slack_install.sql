-- 슬랙 앱 설치: 팀마다 봇 토큰 하나(AES-GCM 암호문)
create table slack_install (
    team_id      bigint primary key references team(id) on delete cascade,
    workspace_id text not null,
    workspace    text not null default '',
    token_enc    text not null,
    installed_by bigint references team_member(id) on delete set null,
    created_at   timestamptz not null default now()
);

-- 디스코드: 서비스 봇을 초대한 서버(길드). 이 서버의 채널만 가져온다(봇 하나를 모든 팀이 같이 쓰므로)
create table discord_install (
    team_id    bigint primary key references team(id) on delete cascade,
    guild_id   text not null,
    created_at timestamptz not null default now()
);

-- 가져오기 남용 막기: 채널마다 1분에 한 번
create table sync_gate (
    team_id    bigint not null references team(id) on delete cascade,
    kind       text not null,
    channel_id text not null,
    last_at    timestamptz not null,
    primary key (team_id, kind, channel_id)
);

-- OAuth state: 팀·사람에 묶고 한 번만, 10분
create table oauth_state (
    state_hash text primary key,
    team_id    bigint not null references team(id) on delete cascade,
    user_id    bigint not null references app_user(id) on delete cascade,
    kind       text not null default 'slack',
    expires_at timestamptz not null
);
