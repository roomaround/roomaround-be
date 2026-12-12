-- 파티별 대화를 최신 메시지부터 지정한 개수만큼 읽는다.
create index party_message_cursor on party_message (party_id, id desc);
