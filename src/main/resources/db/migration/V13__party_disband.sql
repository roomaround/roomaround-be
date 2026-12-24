-- 파티 해산 시각, 참여자 이탈 시각, 투표 이탈자 제외 시각과 초대 만료 시각을 기록한다.
alter table party add column disbanded_at timestamptz;
alter table participant add column left_at timestamptz;
alter table elector add column excluded_at timestamptz;
alter table invitation add column expired_at timestamptz;

create table booking_exclusion (
  party_id uuid not null references booking on delete cascade,
  revision uuid not null,
  member_id uuid not null,
  primary key (party_id, revision, member_id),
  foreign key (party_id, member_id) references participant
);
