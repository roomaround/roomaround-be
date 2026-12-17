-- 기존 이력은 보존하고 신규 가입, 회차, 예약과 플레이 기록의 정합성을 강화한다.
-- 기존 중복이 있으면 자동으로 합치지 않고 전체 이행을 중단한다.
create unique index nickname_case_key on member_account (lower(nickname collate "C"));
alter table theme add column duration_seconds integer check (duration_seconds > 0);
alter table party add column expected_at timestamptz;

alter table candidate add column position smallint check (position between 1 and 3);
create unique index candidate_order on candidate (round_id, position);
alter table poll drop constraint poll_party_id_key;
create unique index one_active_poll on poll (party_id) where status in ('VOTING','TIE');
alter table poll add column selected_theme_id uuid,
    add foreign key (round_id, selected_theme_id) references candidate (round_id, theme_id);
update poll p set selected_theme_id=s.theme_id from selection s where s.round_id=p.round_id;

alter table notification drop constraint notification_pkey,
    drop constraint notification_kind_check;
alter table notification alter column invitation_id drop not null,
    add column round_id uuid,
    add column party_id uuid references party,
    add column created_at timestamptz not null default clock_timestamp(),
    add foreign key (round_id, recipient_id) references elector (round_id, member_id),
    add check ((kind='VOTE_STARTED' and round_id is not null and invitation_id is null)
        or (kind in ('INVITED','ACCEPTED','DECLINED') and invitation_id is not null and round_id is null));
update notification n set party_id=i.party_id from invitation i where i.id=n.invitation_id;
alter table notification alter column party_id set not null;
create unique index notice_once on notification (recipient_id, coalesce(invitation_id,round_id), kind);
create index inbox_order on notification (recipient_id,created_at desc);

alter table booking add column duration_seconds integer check (duration_seconds > 0);
create table play_completion (
    party_id uuid not null references booking,
    member_id uuid not null,
    confirmed_at timestamptz not null default clock_timestamp(),
    primary key (party_id, member_id),
    foreign key (party_id, member_id) references participant
);

alter table review alter column party_id drop not null,
    add foreign key (theme_id) references theme,
    add column half_stars smallint check (half_stars between 1 and 10);
create unique index one_party_review on review (author_id, party_id);
alter table play_record alter column elapsed_seconds drop not null,
    alter column remaining_seconds drop not null,
    add column duration_seconds integer check (duration_seconds > 0),
    add column escaped boolean,
    add check (case when escaped is false then num_nonnulls(elapsed_seconds,remaining_seconds)=0
        else num_nonnulls(elapsed_seconds,remaining_seconds)=2 and
            (duration_seconds is null or elapsed_seconds::bigint+remaining_seconds=duration_seconds) end);
create unique index one_party_record on play_record (member_id, party_id);
