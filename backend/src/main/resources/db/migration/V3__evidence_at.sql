-- 결정 값의 기준 시각(근거 메시지 중 가장 늦은 시각): 이보다 이른 메시지로는 값을 되돌리지 않는다
alter table decision add column evidence_at timestamp;
