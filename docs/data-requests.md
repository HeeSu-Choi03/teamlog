# 열람·삭제 요청 처리 (운영자용)

가입 없이 들어온 요청은 `data_request`에 쌓인다. 처리 기한은 `due_on`(받은 날 + 10일). 처리를 마친 요청은 1년 뒤 자동으로 지워진다.

1. 밀린 것부터 보기
   ```sql
   select id, kind, name, contact, team_hint, chat_name, detail, due_on from data_request where done_at is null order by due_on;
   ```
2. 팀 찾기: `team_hint`(팀 이름이나 링크)로 `team`을, `chat_name`으로 `message.author_name`·`author_aliases`를 찾는다.
3. 본인 확인: 요청 메일로 회신해 그 메일의 주인이자 그 대화에 있던 사람인지 확인한다(대화 날짜·내용 일부). 확인 전에는 아무것도 보내거나 지우지 않는다. 남의 메일로 들어온 요청일 수 있다.
4. 처리
   - 열람: 그 사람이 쓴 메시지와 그 사람이 담당인 할 일을 메일로 보낸다.
   - 삭제: 앱의 "내 메시지 빼기"(`IngestService.optOut`)와 똑같이 한다. 앞으로 올릴 대화에서도 빠지게 `opt_out`에 이름을 넣는 것이 핵심이다.
     ```sql
     insert into opt_out(team_id, chat_name) values (:team, :name) on conflict do nothing;
     update message set body = null, excluded = true, author_aliases = null
      where team_id = :team and (author_name = :name or :name = any(author_aliases));
     ```
     앱은 이름을 NFKC로 바꾸고 소문자, 공백을 정리해 비교한다(`normName`). 위 문장은 글자 그대로 비교하니, 먼저 띄어쓰기·대소문자만 다른 이름을 찾아 그 이름마다 한 번씩 돌린다.
     ```sql
     select distinct author_name from message where team_id = :team
        and lower(regexp_replace(normalize(author_name, NFKC), '\s', '', 'g')) = lower(regexp_replace(normalize(:name, NFKC), '\s', '', 'g'));
     ```
     슬랙·디스코드 ID를 알면(`slack:U…`) 같은 두 문장을 그 ID로도 한 번 더. 그다음 결정 근거 인용문에서 그 사람 문장을 지운다.
5. 닫기
   ```sql
   update data_request set done_at = now(), done_note = '처리 내용' where id = :id;
   ```

## 팀 안에서 보이는 범위

- 승인된 팀원은 결정마다 근거 메시지 최근 3개(작성자 이름, 시각, 본문 앞 300자)를 볼 수 있다(`GET /api/teams/{t}/decisions/{d}/evidence`).
- 빼기한 메시지, 보관 기간이 지나 본문을 지운 메시지, 나갔거나 내보내진 팀원의 메시지는 보이지 않는다.
- 열람 요청에 답할 때 이 범위도 함께 알린다.
