-- R65: 한 채널은 한 팀에만(같은 워크스페이스의 다른 팀이 채널 ID만 알고 대화를 가져가지 못하게)
create unique index slack_channel_one_team on slack_channel(channel_id);
create unique index discord_channel_one_team on discord_channel(channel_id);
