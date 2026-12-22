-- B8: 바뀐 과정에 누가 바꿨는지(팀원이 확인·고침이면 그 팀원, AI 정리면 null)
alter table decision_change add column changed_by bigint references team_member(id) on delete set null;
