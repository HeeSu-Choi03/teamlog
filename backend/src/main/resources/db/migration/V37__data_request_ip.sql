-- R113: 로그인 없이 보내는 열람·삭제 요청을 IP별로 세려고
alter table data_request add column ip text not null default '';
create index data_request_ip on data_request(ip, created_at);
