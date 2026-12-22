-- R80: 내보내졌거나 거절된 뒤 다시 요청한 사람은 정리 담당만 승인한다(되살릴 때 상태를 지워도 기억하게)
alter table team_member add column was_removed boolean not null default false;
