-- R65: 한 채널은 한 팀에만(같은 워크스페이스의 다른 팀이 채널 ID만 알고 대화를 가져가지 못하게)
-- R67: 이미 여러 팀이 같은 채널을 연결했으면 먼저 만든 팀(id가 작은 팀)만 남긴다. 지우는 것은 연결 정보뿐, 가져온 대화는 그대로
delete from slack_channel a using slack_channel b where a.channel_id = b.channel_id and a.team_id > b.team_id;
delete from discord_channel a using discord_channel b where a.channel_id = b.channel_id and a.team_id > b.team_id;
create unique index slack_channel_one_team on slack_channel(channel_id);
create unique index discord_channel_one_team on discord_channel(channel_id);
