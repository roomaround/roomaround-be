-- 최근 저장 순 찜 목록 조회를 위해 저장 시각과 보조 정렬 인덱스를 추가한다.
alter table bookmark
    add column saved_at timestamptz not null default clock_timestamp();

create index bookmarks_by_member_saved_at
    on bookmark (member_id, saved_at desc, theme_id desc);
