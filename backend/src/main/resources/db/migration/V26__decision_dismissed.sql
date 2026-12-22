-- 결정 아님(B5·B9): 장부에서 빠진다. 같은 주제로 다른 값이 나오면 다시 확인 필요로 돌아온다
alter table decision drop constraint decision_status_check;
alter table decision add constraint decision_status_check check (status in ('NEEDS_CHECK', 'AI_CONFIDENT', 'CONFIRMED', 'DISMISSED'));
