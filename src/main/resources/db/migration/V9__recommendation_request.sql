-- 같은 추천 요청을 재시도하면 새 회차를 만들지 않고 처음 만든 회차를 돌려주도록 요청 식별자를 보관한다.
alter table recommendation
    add column request_id uuid,
    add column previous_round_id uuid;
create unique index recommendation_request on recommendation (party_id, request_id) where request_id is not null;
