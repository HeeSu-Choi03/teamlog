-- B2·B3b: 정리를 백그라운드로 돌리고 진행 단계를 보여 준다. 팀마다 동시에 하나만
create table summarize_job (
    id bigserial primary key,
    team_id bigint not null references team(id) on delete cascade,
    status text not null default 'RUNNING', -- RUNNING, DONE, FAILED
    step int not null default 0,            -- 1 메시지 읽기, 2 참여자 찾기, 3 결정과 할 일 찾기, 4 이어 붙이기
    total int not null default 0,           -- 이번에 정리할 메시지 수
    done int not null default 0,            -- 정리를 마친 메시지 수(실패한 조각은 빼고)
    authors int not null default 0,
    first_at timestamp,
    last_at timestamp,
    started_at timestamptz not null default now(),
    beat timestamptz not null default now(), -- 마지막으로 진행이 움직인 때(10분 넘게 멈추면 실패로 본다)
    finished_at timestamptz
);
create unique index summarize_job_running on summarize_job(team_id) where status = 'RUNNING';
create index summarize_job_team on summarize_job(team_id, id desc);
