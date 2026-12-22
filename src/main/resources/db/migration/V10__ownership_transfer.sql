-- 파티당 하나의 대기 중인 방장 위임 요청을 보장하고 응답·철회 이력을 저장한다.
create table ownership_transfer (
    id uuid primary key,
    party_id uuid not null references party,
    from_member_id uuid not null references member_account,
    to_member_id uuid not null references member_account,
    status text not null check (status in ('PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED')),
    created_at timestamptz not null default clock_timestamp(),
    decided_at timestamptz,
    check (from_member_id <> to_member_id),
    check ((status = 'PENDING') = (decided_at is null))
);

create unique index pending_ownership_transfer on ownership_transfer (party_id) where status = 'PENDING';
create index ownership_transfer_by_party on ownership_transfer (party_id, created_at desc);
