-- 결정 상세의 "문제 신고": 잘못 정리됨(WRONG), 개인정보가 보임(PRIVACY)
create table decision_report (
    id          bigserial primary key,
    team_id     bigint not null references team(id) on delete cascade,
    decision_id bigint not null references decision(id) on delete cascade,
    member_id   bigint references team_member(id) on delete set null,
    kind        text not null check (kind in ('WRONG', 'PRIVACY')),
    note        text not null default '' check (length(note) <= 500),
    created_at  timestamptz not null default now(),
    resolved_at timestamptz
);
-- 같은 사람이 같은 결정에 같은 종류로 여러 번 눌러도 열린 신고는 하나
create unique index decision_report_open on decision_report(decision_id, member_id, kind) where resolved_at is null;
