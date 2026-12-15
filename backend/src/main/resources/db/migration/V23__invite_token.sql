-- 참여 링크는 팀 번호 대신 무작위 토큰(122비트). 새로 만들면 옛 토큰은 invite_prev에 두어 '이 링크는 더 쓸 수 없어요'로 알린다
alter table team add column invite_token text not null default replace(gen_random_uuid()::text, '-', ''),
                 add column invite_prev text;
create unique index team_invite on team (invite_token);
create index team_invite_prev on team (invite_prev);
