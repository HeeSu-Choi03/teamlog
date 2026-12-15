-- B3c: '빈틈 그대로 정리'로 올린 파일이 남긴 빠진 기간(장부 맨 위에 보여 준다)
alter table source add column gap_from timestamp, add column gap_to timestamp;
