# 열람·삭제 요청 처리 (운영자용)

가입 없이 들어온 요청은 `data_request`에 쌓인다. 처리 기한은 `due_on`(받은 날 + 10일).

1. 밀린 것부터 보기
   ```sql
   select id, kind, name, contact, team_hint, chat_name, detail, due_on from data_request where done_at is null order by due_on;
   ```
2. 팀 찾기: `team_hint`(팀 이름이나 링크)로 `team`을, `chat_name`으로 `message.author_name`·`author_aliases`를 찾는다.
3. 본인 확인: 요청 메일로 회신해 그 대화에 있던 사람인지 확인한다(대화 날짜·내용 일부).
4. 처리
   - 열람: 그 사람이 쓴 메시지와 그 사람이 담당인 할 일을 메일로 보낸다.
   - 삭제: 팀원이면 앱의 "내 메시지 빼기"와 같은 처리(`message.excluded`)를 하고, 결정 근거 인용문에서 그 사람 문장을 지운다.
5. 닫기
   ```sql
   update data_request set done_at = now(), done_note = '처리 내용' where id = :id;
   ```
