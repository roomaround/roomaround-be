# 탈퇴 사전 확인과 계정 정리, 재가입 처리 구현 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `member`(auth, AppleExchange, Sessions, Signup), `party`(#41), `play`, `notification`, `view`, `ArchitectureTest` 및 `12-settings.yaml` 계약 확인.
- [x] Flyway `V19__member_withdrawal.sql`(`member_withdrawal`, `apple_revocation`) 작성.
- [x] `MemberWithdrawal`, `PostgresMemberWithdrawal`, `AppleGrant.decrypt`, `AppleRevoker` 구현.
- [x] `PartyMembership.leaveAllForWithdrawal`, `PlayRecords.deleteAllForMember`, `Inbox.deleteAllForRecipient`, `PartyScreens.ownedActiveCards` 구현.
- [x] `WithdrawalOrchestrator`, `WithdrawalHttpApi`, `WithdrawalHttpModels`, `WithdrawalHttpContract` 구현.
- [x] `docs/api/mobile/12-settings.yaml`의 `withdrawalPlan`, `withdraw` `x-status: develop` 및 설명·예시 갱신.
- [x] 단위 테스트(AES-GCM 암복호화·요청 검증)와 실제 PostgreSQL(Testcontainers) 통합 테스트 작성.
- [x] `ktlintCheck`, `detektCheck`, Docker Testcontainers 통합 테스트, `check_docs.py` 로컬 검증 통과.
- [ ] 독립 리뷰 통과 및 Draft PR 생성.
