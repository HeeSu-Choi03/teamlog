-- 요금: 무료(FREE)는 올리기 3회, 유료(PAID)는 팀당 한 번 결제로 끝나는 날까지. 결제대행사 붙기 전에는 운영자가 PAID로 바꾼다
alter table team add column plan text not null default 'FREE' check (plan in ('FREE', 'PAID'));
alter table team add column paid_at timestamptz;
