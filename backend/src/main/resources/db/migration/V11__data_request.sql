-- 가입 없이 쓰는 열람(ACCESS)·삭제(DELETE) 요청. 팀 밖 사람도 쓴다. 처리 기한 10일(due_on)
create table data_request (
    id          bigserial primary key,
    kind        text not null check (kind in ('ACCESS', 'DELETE')),
    name        text not null check (length(name) between 1 and 50),
    contact     text not null check (length(contact) between 3 and 200),
    team_hint   text not null default '' check (length(team_hint) <= 200),
    chat_name   text not null default '' check (length(chat_name) <= 50),
    detail      text not null default '' check (length(detail) <= 2000),
    created_at  timestamptz not null default now(),
    due_on      date not null,
    done_at     timestamptz,
    done_note   text
);
create index data_request_open on data_request(due_on) where done_at is null;
create index data_request_contact on data_request(lower(contact), created_at);
