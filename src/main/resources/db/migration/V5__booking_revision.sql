-- 취소 후에도 처리한 요청 키를 보존해 이전 요청이 새 예약을 만들거나 취소하지 못하게 한다.
create table booking_request (
    party_id uuid not null references party,
    revision uuid not null,
    primary key (party_id, revision)
);

alter table booking add column revision uuid not null default gen_random_uuid();
insert into booking_request(party_id,revision) select party_id,revision from booking;
alter table booking alter column revision drop default,
    add foreign key (party_id,revision) references booking_request;
