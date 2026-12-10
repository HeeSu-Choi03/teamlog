-- 팀원과 슬랙·디스코드 사용자 ID 연결: 이름을 바꿔도 같은 사람. message.author_aliases에는 'slack:U…'·'discord:…'로 들어 있다
create table member_account (
    team_id   bigint not null references team(id) on delete cascade,
    member_id bigint not null references team_member(id) on delete cascade,
    provider  text not null check (provider in ('slack', 'discord')),
    ext_id    text not null,
    primary key (team_id, provider, ext_id)
);
