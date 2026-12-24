-- 플레이 기록에 테마 정보와 요청 멱등 키를 저장하고 최신순 커서 조회를 지원한다.
alter table play_record
    add column theme_id uuid references theme,
    add column theme_name text check (theme_name is null or (btrim(theme_name) <> '' and char_length(theme_name) <= 100)),
    add column request_id uuid;

create unique index play_record_request_once on play_record (member_id, request_id) where request_id is not null;
create index records_by_owner_cursor on play_record (member_id, played_at desc, id desc);
