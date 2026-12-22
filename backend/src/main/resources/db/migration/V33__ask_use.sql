-- R65 P3-6: 물어보기는 AI를 부르니 사람마다 하루 한도를 센다
create table ask_use (
    user_id bigint not null references app_user(id) on delete cascade,
    day     date   not null,
    n       int    not null,
    primary key (user_id, day)
);
