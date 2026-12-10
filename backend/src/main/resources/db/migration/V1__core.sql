-- 팀로그 핵심 스키마 (기획안 5장·6-2 정책 반영)
create extension if not exists vector;

create table app_user (
    id           bigserial primary key,
    kakao_id     text unique,
    email        text unique,
    display_name text not null,
    created_at   timestamptz not null default now(),
    check (kakao_id is not null or email is not null)
);

create table team (
    id                    bigserial primary key,
    name                  text not null,
    kind                  text not null default 'CLASS',          -- 수업 팀플 등
    ends_on               date,                                   -- 끝나는 날: 다음 날부터 30일 뒤 원문·인용 삭제, 1년 뒤 결정·할 일 삭제
    deletion_scheduled_at timestamptz,                            -- 팀 삭제 예약(7일 유예, 정리 담당 누구나 취소)
    created_at            timestamptz not null default now()
);

-- 역할: ORGANIZER(정리 담당, 여러 명) / MEMBER. 상태: 승인제
create table team_member (
    id           bigserial primary key,
    team_id      bigint not null references team(id) on delete cascade,
    user_id      bigint not null references app_user(id),
    role         text not null default 'MEMBER' check (role in ('ORGANIZER', 'MEMBER')),
    status       text not null default 'PENDING' check (status in ('PENDING', 'APPROVED', 'REJECTED', 'REMOVED', 'LEFT')),
    written_name text not null,                                   -- 본인이 적은 단톡 속 이름
    chat_name    text,                                            -- 승인 때 정리 담당이 연결한 대화 속 이름
    requested_at timestamptz not null default now(),
    decided_by   bigint references team_member(id) on delete set null,
    decided_at   timestamptz,
    unique (team_id, user_id)
);
-- 같은 팀에서 대화 속 이름 하나에는 승인된 사람 한 명만
create unique index team_member_chat_name_once on team_member (team_id, chat_name) where status = 'APPROVED';

-- 대화가 들어온 곳: 카톡 파일, 붙여넣기, 슬랙, 디스코드, 회의 기록
create table source (
    id            bigserial primary key,
    team_id       bigint not null references team(id) on delete cascade,
    kind          text not null check (kind in ('KAKAO_FILE', 'PASTE', 'SLACK', 'DISCORD', 'MEETING')),
    uploaded_by   bigint references team_member(id) on delete set null,
    covered_until timestamptz,                                    -- "○○ 대화까지"
    created_at    timestamptz not null default now()
);

create table message (
    id          bigserial primary key,
    team_id     bigint not null references team(id) on delete cascade,
    source_id   bigint not null references source(id) on delete cascade,
    msg_key     text not null,                                    -- 파서 키(작성자·분·순번·본문 해시). 증분 업로드 중복 제거
    author_name text not null,
    at          timestamp not null,
    seq         int not null,
    body        text,                                             -- 보관 기간 뒤 null로 지움
    excluded    boolean not null default false,                   -- "내 메시지 빼기"
    unique (team_id, msg_key)
);
create index message_team_at on message (team_id, at);

-- "내 메시지 빼기": 이후 업로드에서도 계속 제외
create table opt_out (
    team_id    bigint not null references team(id) on delete cascade,
    chat_name  text not null,
    created_at timestamptz not null default now(),
    primary key (team_id, chat_name)
);

create table decision (
    id           bigserial primary key,
    team_id      bigint not null references team(id) on delete cascade,
    topic        text not null,
    topic_norm   text not null,                                   -- 공백 빼고 소문자: 같은 주제 판단
    value        text not null,
    proposed     text,                                            -- 확정(CONFIRMED) 값과 다른 AI 값 후보. 사람이 확인해야 바뀜
    status       text not null default 'NEEDS_CHECK' check (status in ('NEEDS_CHECK', 'AI_CONFIDENT', 'CONFIRMED')),
    confirmed_by bigint references team_member(id) on delete set null,
    updated_at   timestamptz not null default now()
);

-- 바뀐 과정(18일 → 17일)
create table decision_change (
    id          bigserial primary key,
    decision_id bigint not null references decision(id) on delete cascade,
    old_value   text,
    new_value   text not null,
    changed_at  timestamptz not null default now()
);

-- 근거 인용: 메시지가 빠지면 근거도 사라진다
create table decision_evidence (
    decision_id bigint not null references decision(id) on delete cascade,
    message_id  bigint not null references message(id) on delete cascade,
    primary key (decision_id, message_id)
);

create table todo (
    id          bigserial primary key,
    team_id     bigint not null references team(id) on delete cascade,
    decision_id bigint references decision(id) on delete set null,  -- 결정이 바뀌면 "다시 확인"
    task        text not null,
    owner_id    bigint references team_member(id) on delete set null,
    due         date,
    done        boolean not null default false,                  -- 본인 체크만(약속 보드)
    recheck     boolean not null default false
);

-- 자주 찾는 길과 cascade 삭제용 인덱스
create index team_member_pending on team_member (team_id, status);
create index message_source on message (source_id);
create unique index decision_topic_once on decision (team_id, topic_norm);
create index decision_change_decision on decision_change (decision_id);
create index decision_evidence_message on decision_evidence (message_id);
create index todo_team on todo (team_id);
create index todo_decision on todo (decision_id);
create index todo_owner on todo (owner_id);
