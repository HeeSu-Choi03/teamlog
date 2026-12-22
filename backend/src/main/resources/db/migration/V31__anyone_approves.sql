-- D4 누가 승인할 수 있나요: 정리 담당만(기본) / 들어온 팀원 누구나
alter table team add column anyone_approves boolean not null default false;
