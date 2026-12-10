-- 슬랙 앱 설치: 팀마다 봇 토큰 하나(AES-GCM 암호문)
create table slack_install (
    team_id      bigint primary key references team(id) on delete cascade,
    workspace_id text not null,
    workspace    text not null default '',
    token_enc    text not null,
    installed_by bigint references team_member(id) on delete set null,
    created_at   timestamptz not null default now()
);

-- OAuth state: 팀·사람에 묶고 한 번만, 10분
create table oauth_state (
    state_hash text primary key,
    team_id    bigint not null references team(id) on delete cascade,
    user_id    bigint not null references app_user(id) on delete cascade,
    expires_at timestamptz not null
);
