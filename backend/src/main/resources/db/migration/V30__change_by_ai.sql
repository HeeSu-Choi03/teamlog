-- B8 보완: AI 정리와 사람 변경을 따로 표시(changed_by가 비는 경우는 V29 이전 기록·나간 팀원도 있어 AI로 보면 안 된다)
alter table decision_change add column by_ai boolean not null default false;
