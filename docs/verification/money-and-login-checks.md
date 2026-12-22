# 돈과 로그인 점검표

> 2026-12-22. 돈·로그인·개인정보를 다루는 기능 66개를 같은 네 가지 질문으로 점검한 결과다. 칸마다 그것을 확인하는 테스트를 적었다.

눈에 띄는 곳을 골라 보는 검토로는 무엇을 안 봤는지 알 수 없다. 그래서 기능을 먼저 모두 늘어놓고, 기능마다 같은 것을 물었다.

1. **동시에 일어나면** — 두 사람이, 또는 사람과 예약 작업이 같은 것을 같은 순간에 바꾸면?
2. **응답을 못 받으면** — 사용자가 답을 못 받아 다시 누르거나, 토스·은행이 답하지 않으면?
3. **중간에 서버가 꺼지면** — 돈은 나갔는데 결과를 적지 못했으면?
4. **남의 것이면** — 다른 사람의 주문·카드·계좌를 가리키면?

## 읽는 법

- `` `클래스.메서드` ``는 `backend/src/test`의 테스트다. 이름이 실제로 있는지는 `python3 backend/tools/check-test-names.py`로 확인한다.
- **코드만**은 코드를 읽어 막혀 있음을 확인했지만 그 상황을 직접 만드는 테스트는 없다는 뜻이다.
- **한계**는 막지 않는다는 뜻이다.
- "트랜잭션 하나다"는 중간에 꺼지면 전부 되돌아가 반쯤 된 상태가 없다는 뜻이다.
- 칸 264개 가운데 테스트가 있는 칸이 163개, 코드만 확인한 칸이 13개다. 한계를 적은 칸은 14개다. 나머지는 해당 없거나 한 트랜잭션이라 따로 볼 것이 없다.

## 1. 구매·자동구매·가격제안·매물

| 기능 | 동시에 일어나면 | 응답을 못 받으면 | 중간에 서버가 꺼지면 | 남의 것이면 |
|---|---|---|---|---|
| 매물 구매 | `PurchaseApiTest.concurrentBuyersGetOneOrder`(다섯 명)<br>`PointPurchaseFlowTest.samePointsCannotPayTwoOrdersAtOnce`(같은 포인트)<br>`ListingContentionTest.onlyOneOfTwoRivalsTakesTheListing`(자동구매·숨김·가격 수정·제안 수락) | 구매자: `PurchaseApiTest.idempotentReplay` `PurchaseApiTest.retryAfterServerErrorReturnsTheEarlierPayment`<br>토스: `PurchaseApiTest.ambiguousKeepsListingHeld` | 승인 전: `AutomaticPurchaseMatchingTest.releasesStalledHumanPaymentAndUnlocksTheCard`<br>승인 후: `PaymentRecoveryTest.widgetPaymentLostAfterApprovalIsCompletedByLookup` | `PurchaseApiTest.othersPaymentMethodIsForbidden` `PurchaseApiTest.keyOfAnotherBuyerIsNotReplayed`<br>결제 조회: `RefundExecutionTest.paymentDetailOwnership` |
| 제안가로 구매 | `ListingContentionTest.acceptedOfferIsPaidOnce`(두 기기)<br>`OfferConcurrencyTest.paymentClaimAndExpiryContendOnTheListingLockAndExactlyOneWins`(예약 만료) | 매물 구매와 같은 코드<br>`PaymentRecoveryTest.lateConfirmationMarksTheOfferPaid` | 매물 구매와 같은 코드 | `OfferApiTest.onlyTheReservedBuyerMayPayAndPaymentMarksPaid` |
| 자동구매 결제 | `AgentMatchRaceTest.cancelAndMatchNeverBothWin`(취소)<br>`AgentMatchRaceTest.revocationAndClaimDoNotDeadlock`(카드 해지)<br>`PaymentRecoveryTest.concurrentMarkerCommitsShareOneKey`(승인 두 번) | `AutomaticPurchaseMatchingTest.unknownKeepsListingHeld` | 승인 전: `AutomaticPurchaseMatchingTest.resumesUnissuedPayments`<br>승인 후: `PaymentRecoveryTest.revokedCardAfterApprovalIsLookedUp` | 사람이 부르는 API가 없다<br>`AutomaticPurchaseMatchingTest.ownListingIsNotMatched` |
| 결과를 모르는 결제 확인(30초마다) | `PaymentRecoveryTest.markUnknownDoesNotOverwriteConcurrentSuccess` | `AutomaticPurchaseMatchingTest.reconciliationReplaysSameKey`<br>`AutomaticPurchaseMatchingTest.undeterminedGoesToReview` | 확인 중 상태가 그대로 남아 다음 주기가 다시 본다 | 해당 없음 |
| 승인 뒤 끊긴 결제 찾기(1분마다) | `PaymentRecoveryTest.justIssuedOldPaymentIsLeftToItsRequest` | 외부를 부르지 않는다 | `PurchaseCompensationApiTest.issuedButUnsettledIsScannable`<br>`PaymentRecoveryTest.widgetPaymentUndeterminedGoesToReview` | 해당 없음 |
| 승인 전에 멈춘 자동구매 이어 하기(30초마다) | `PaymentRecoveryTest.alreadyIssuedPaymentIsNotFailedByResume`<br>`AutomaticPurchaseMatchingTest.unissuedPaymentsOnOneCardDoNotWaitForEachOther` | 자동구매 결제와 같은 코드 | `AutomaticPurchaseMatchingTest.resumesUnissuedPayments` | 사람이 산 결제는 건드리지 않는다: `AutomaticPurchaseMatchingTest.resumeSkipsHumanSavedCardPayments` |
| 승인 전에 멈춘 구매 정리(1분마다) | `PaymentRecoveryTest.stalledReleaseBacksOffFromConcurrentMarker`<br>`PaymentRecoveryTest.noMarkerOnReleasedPayment` | 외부를 부르지 않는다 | `AutomaticPurchaseMatchingTest.releaseLeavesEveryOtherPaymentAlone` | 해당 없음 |
| 승인됐는데 주문을 못 만들었을 때 되돌리기 | `PaymentRecoveryTest.compensationLeavesListingHeldByAnotherPayment`<br>`PaymentRecoveryTest.lateSuccessOnFailedPaymentIsCompensated` | DB 응답만 끊김: `PaymentRecoveryTest.compensationLeavesCompletedOrderAlone` | `PaymentRecoveryTest.compensationIsAtomic`<br>`PaymentRecoveryTest.lookupSuccessThatCannotBeFinalizedIsCompensated` | 해당 없음 |
| 자동구매 등록 | `AgentApiTest.concurrentRegistrationsCreateOnlyOne`(여덟 건) | `AgentApiTest.idempotentReplay` | 저장만 되고 매칭 전에 꺼지면 1분마다 다시 찾는다: `AutomaticPurchaseMatchingTest.recoveryScanServesAgentThatYielded` | 남의 카드: `AgentApiTest.othersPaymentMethodIsForbidden` |
| 자동구매 다시 등록 | `AgentApiTest.concurrentRecreationsCreateOnlyOne` | `AgentApiTest.recreateOncePerSource` | 등록과 같다 | `AgentApiTest.othersCannotChangeMyAgent` |
| 자동구매 수정 | `AgentMatchRaceTest.editWinsOverStaleClaim` `AgentMatchRaceTest.claimWinsOverLateUserRequest`(매칭)<br>`AgentMatchRaceTest.editWaitsForRevocationOfTheNewCard`(카드 해지) | 다시 보내면 버전이 달라 409: `AgentApiTest.versionConflictChangesNothing` | 등록과 같다 | `AgentApiTest.othersCannotChangeMyAgent` |
| 자동구매 연장 | `AgentMatchRaceTest.extensionWinsOverStaleExpiry` `AgentMatchRaceTest.expiryWinsOverLateExtension` | 수정과 같다 | 등록과 같다 | `AgentApiTest.othersCannotChangeMyAgent` |
| 자동구매 취소 | `AgentMatchRaceTest.cancelAndMatchNeverBothWin` | 다시 누르면 409: `AgentApiTest.cancelThenNotMutable` | 트랜잭션 하나다 | `AgentApiTest.othersCannotChangeMyAgent` |
| 자동구매 만료 | `AgentMatchRaceTest.extensionWinsOverStaleExpiry`<br>`AutomaticPurchaseMatchingTest.expiryLeavesHeldAgentsAlone` | 외부를 부르지 않는다 | 한 건이 트랜잭션 하나다. 다음 주기가 다시 본다 | 해당 없음 |
| 놓친 짝 다시 찾기(1분마다) | `AutomaticPurchaseMatchingTest.doesNotTouchAgentsWhenLockedListingIsNoLongerAvailable` | 자동구매 결제와 같은 코드 | `AutomaticPurchaseMatchingTest.recoveryScanContinuesAfterFailure` | 해당 없음 |
| 가격제안 보내기 | `OfferConcurrencyTest.concurrentCreatesLeaveOnePendingOffer` | 다시 누르면 409: `OfferApiTest.limitsThreeOffersPerListingAndOnePendingAtATime` | 트랜잭션 하나다 | 내 매물에는 못 보낸다: `OfferApiTest.createValidatesSchemaListingAndPriceWithoutTouchingTheListing` |
| 가격제안 수락 | `OfferConcurrencyTest.concurrentAcceptsReserveTheListingExactlyOnce`(두 제안)<br>`OfferConcurrencyTest.acceptRejectsAnOfferCommittedWhileItWaitedForTheListing`(새 제안)<br>`ListingContentionTest.onlyOneOfTwoRivalsTakesTheListing`(구매) | 다시 누르면 409: `OfferApiTest.acceptReservesTheListingRejectsTheRestAndBlocksASecondAcceptance` | 트랜잭션 하나다 | 같은 테스트 |
| 가격제안 거절·철회 | 코드만: 매물 행을 잠그고 `PENDING`일 때만 바꾼다(`OfferService.reject` `OfferService.withdraw`) | 수락과 같다 | 트랜잭션 하나다 | 수락과 같은 테스트 |
| 제안 예약 만료(30초마다) | `OfferConcurrencyTest.paymentClaimAndExpiryContendOnTheListingLockAndExactlyOneWins` | 외부를 부르지 않는다 | `OfferApiTest.orphanedAcceptedOffersExpireAfterTheListingLeftTheReservation`<br>풀린 뒤 매칭 전에 꺼지면 1분마다 다시 찾는다 | 해당 없음 |
| 매물 등록 | 판매 정지: `ListingApiTest.sellerStatusStaysPutUntilRegistrationCommits`<br>카드 해지: `PaymentMethodApiTest.listingEligibilityWaitsForRevocation` | `ListingApiTest.sameKeyReplaysOriginalResponseAndDifferentBodyIsRejected` | 자동구매 결제와 같다 | 로그인한 회원 본인 이름으로만 올라간다 |
| 매물 가격·조건 수정 | `ListingContentionTest.onlyOneOfTwoRivalsTakesTheListing` | 다시 보내면 버전이 달라 409: `ListingApiTest.rejectsStaleVersionAndForeignListing` | 자동구매 결제와 같다 | `ListingApiTest.rejectsStaleVersionAndForeignListing` |
| 매물 숨김·삭제·다시 팔기 | `ListingContentionTest.onlyOneOfTwoRivalsTakesTheListing`(숨김) | 다시 보내면 버전이 달라 409: `ListingLifecycleApiTest.checksOwnershipVersionStateAndUnknownFields` | 트랜잭션 하나다 | `ListingLifecycleApiTest.checksOwnershipVersionStateAndUnknownFields`<br>`ListingApiTest.adminCannotEditOrHideSomeoneElsesListing` |
| 공연이 시작된 매물 내리기·자동 인하(5초마다) | 시작한 공연은 내리기 전에도 못 산다: `PurchaseApiTest.startedSessionIsNotPurchasable` | 외부를 부르지 않는다 | `ListingSchedulerIntegrationTest.overlappingWindowsCallMatchingTwiceWithoutStoringAnything` | 해당 없음 |

## 2. 주문·분쟁·정산·환불·페널티

| 기능 | 동시에 일어나면 | 응답을 못 받으면 | 중간에 서버가 꺼지면 | 남의 것이면 |
|---|---|---|---|---|
| 구매확정 | `OrderContentionTest.onlyOneOfTwoRivalsMovesTheOrder`(확정·자동확정·분쟁 접수) | `OrderStateApiTest.confirmIsIdempotent` | 트랜잭션 하나다 | `OrderStateApiTest.confirmOwnershipAndTerminality` `OrderStateApiTest.onlyTheRightPartyMovesTheOrder` |
| 판매자 취소 | `OrderContentionTest.onlyOneOfTwoRivalsMovesTheOrder`(취소·티켓 보냄·받음·자동확정·분쟁 접수) | `OrderStateApiTest.cancelIsIdempotent` | 트랜잭션 하나다. 카드 취소는 아래 "환불"이 한다 | `OrderStateApiTest.buyerCannotCancel` `OrderStateApiTest.onlyTheRightPartyMovesTheOrder` |
| 티켓 보냄·받음 | `OrderContentionTest.onlyOneOfTwoRivalsMovesTheOrder` | 다시 누르면 409: `OrderStateApiTest.repeatedTicketMarksChangeNothing` | 트랜잭션 하나다 | `OrderStateApiTest.buyerCannotMarkTicketSent` `OrderStateApiTest.onlyTheRightPartyMovesTheOrder` |
| 자동 구매확정 | `OrderContentionTest.onlyOneOfTwoRivalsMovesTheOrder`<br>`SettlementExecutionTest.disputeAfterScanBlocksConfirm` | 외부를 부르지 않는다 | 한 건이 트랜잭션 하나다. 다음 주기가 다시 본다 | 해당 없음 |
| 분쟁 접수 | `OrderContentionTest.onlyOneOfTwoRivalsMovesTheOrder`<br>이체와: `SettlementAfterDisputeTest.disputeWaitsForInFlightTransferClaim` | 코드만: 주문이 이미 분쟁 중이라 다시 누르면 409다(`DisputeService.open`) | 트랜잭션 하나다. 증빙 파일: `DisputeApiTest.rolledBackDisputeLeavesNoEvidenceFile`<br>한계: 파일을 쓴 순간 서버가 죽으면 파일만 남는다 | `DisputeApiTest.onlyBuyerCanOpen` |
| 분쟁 판정(관리자) | `DisputeApiTest.opposingResolutionsHaveOneWinner` | `DisputeApiTest.resolutionRolledBackByDeadlockCanBeRetriedWithTheSameKey` | 트랜잭션 하나다. 돈은 아래 행들이 보낸다 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 정산 이체 | `SettlementExecutionTest.concurrentExecutionsTransferOnce` `SettlementAfterDisputeTest.disputeWaitsForInFlightTransferClaim` | `SettlementExecutionTest.neverSendsTwice` `SsafyBankTransferGatewayTest.serverErrorIsUnknown` `SsafyBankTransferGatewayTest.successWithoutResponseCodeIsUnknown` | `SettlementExecutionTest.interruptedTransferIsReconciledNotResent`<br>한계: 실제로 안 나간 건은 사람이 마무리한다 | 해당 없음 |
| 실패한 정산 다시 보내기 | 이체 중 계좌 교체: `SettlementExecutionTest.retriesWhenAccountWasReplacedDuringTheTransfer` | 정산 이체와 같은 코드 | 트랜잭션 하나다. 다음 주기가 다시 본다 | 해당 없음 |
| 결과를 모르는 정산 확인 | 한계: 서버가 한 대라 자기 자신과 겹치지 않는다. 늘리면 막을 장치가 필요하다 | `SettlementExecutionTest.reconcilesByHistoryLookup` `SettlementExecutionTest.undeterminedGoesToReview` | `SettlementExecutionTest.crashAfterLookupIsLookedUpAgain` | 해당 없음 |
| 이체 도중 끊긴 정산 찾기 | 코드만: 응답 대기 상한보다 오래된 것만 본다. 순서대로는 `SettlementExecutionTest.freshTransferIsLeftAlone` | 외부를 부르지 않는다 | `SettlementExecutionTest.interruptedTransferIsReconciledNotResent` | 해당 없음 |
| 계좌를 바꾼 뒤의 정산 | `SettlementExecutionTest.retriesWhenAccountWasReplacedDuringTheTransfer` `LinkedAccountApiTest.concurrentVerificationsLeaveOneVerifiedAccount` | `SettlementExecutionTest.looksUpTheAccountItWasSentTo` | `SettlementExecutionTest.interruptedTransferIsLookedUpAtTheOldAccountAfterReplacement` | `LinkedAccountApiTest.ownershipAndState` |
| 환불(카드 취소) | `RefundExecutionTest.concurrentExecutionsCancelWithOneKeyAndFinalizeOnce` | `RefundExecutionTest.retriesWithSameKey` `RefundExecutionTest.keyLookupOutageLeavesUnknown` | `RefundExecutionTest.crashAfterProviderCancelIsFinishedWithTheSameKey` | 해당 없음 |
| 결과를 모르는 환불 확인 | 환불과 같은 코드 | `RefundExecutionTest.retriesWithSameKey` `RefundExecutionTest.longUnknownRefundIsResentBeforeEscalation` | 환불과 같은 코드 | 해당 없음 |
| 판매자 페널티 청구 | 한계: 청구와 판매자의 카드 해지·교체가 같은 순간에 겹치면 막지 않는다 | `RefundExecutionTest.penaltyRetriesWithSameOrderId` `RefundExecutionTest.unknownPenaltyIsLookedUpBeforeChargingAnotherCard` `RefundExecutionTest.undeterminedPenaltyIsEscalated` | `RefundExecutionTest.longUnknownPenaltyIsRetriedBeforeGivingUp` | 해당 없음 |
| 포인트 적립·사용·복원 | `PointLedgerTest.concurrentRedemptionsNeverOverdraw` `PointPurchaseFlowTest.samePointsCannotPayTwoOrdersAtOnce` `PointPurchaseFlowTest.concurrentFinalizationsDoNotDeadlock` | `PointLedgerTest.sameReasonAndReferenceIsRecordedOnce` | `PointLedgerTest.requiresCallersTransaction` | 직접 움직이는 API가 없다 |
| 관리자 결제 판정 | `AdminReconciliationApiTest.opposingPaymentDecisions` | `AdminReconciliationApiTest.repeatedDecisionIsAppliedOnce` | 코드만: 판정은 트랜잭션 하나이고, 풀린 매물의 짝은 1분마다 다시 찾는다 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 관리자 정산 판정 | `AdminReconciliationApiTest.opposingSettlementDecisions` | `AdminReconciliationApiTest.repeatedDecisionIsAppliedOnce` | `AdminReconciliationApiTest.decisionRollsBackWithoutRecord`<br>한계: 관리자가 "안 나갔다"고 잘못 정하면 두 번 나갈 수 있다 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 관리자 환불 판정·다시 시도 | `AdminReconciliationApiTest.opposingRefundDecisions` `AdminReconciliationApiTest.concurrentRefundRetriesOpenOnce` | `AdminReconciliationApiTest.repeatedDecisionIsAppliedOnce` | 트랜잭션 하나다. 실제 취소는 "환불"이 한다 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 관리자 페널티 판정 | `AdminReconciliationApiTest.opposingPenaltyDecisions` | `AdminReconciliationApiTest.repeatedDecisionIsAppliedOnce` | 트랜잭션 하나다 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 판매자 제재 | `SellerSanctionFlowTest.concurrentResolutionsCountBoth` `SellerSanctionFlowTest.concurrentResolutionsOfDifferentSellers` | 외부를 부르지 않는다 | 분쟁 판정과 같은 트랜잭션이다 | 분쟁 판정에서만 불린다 |
| 임시 판매 정지 풀기 | 코드만: 새 제재를 기다린 뒤 조건을 다시 본다. 순서대로는 `SellerSuspensionExpiryTest.liftsOnlyElapsedTemporarySuspensions` | 외부를 부르지 않는다 | UPDATE 하나다. 다음 주기가 다시 본다 | 해당 없음 |
| 주문을 못 만든 결제의 환불 만들기 | `PaymentRecoveryTest.concurrentCompensationsCreateOneRefund` `PaymentRecoveryTest.confirmationAndCompensationHaveOneWinner` | `PaymentRecoveryTest.compensationLeavesCompletedOrderAlone` | `PaymentRecoveryTest.compensationIsAtomic` `PaymentRecoveryTest.lookupSuccessThatCannotBeFinalizedIsCompensated` | 해당 없음 |

## 3. 로그인·회원·계좌·카드

| 기능 | 동시에 일어나면 | 응답을 못 받으면 | 중간에 서버가 꺼지면 | 남의 것이면 |
|---|---|---|---|---|
| 회원가입 | `AuthApiTest.concurrentSignupsShareOneTicket` `AuthApiTest.signupLosesToConcurrentNickname` `AuthApiTest.signupLosesToConcurrentPhoneVerification` | 다시 누르면 409이고 계정은 하나다: `AuthApiTest.ticketIsSingleUse` | 트랜잭션 하나다 | `AuthApiTest.signupRejectsWrongCode` `AuthApiTest.rejectsWrongPurpose` |
| 로그인 | `AuthApiTest.concurrentAttemptsShareOneLimit` `AuthApiTest.loginRacingPasswordResetLeavesNoSession` | 다시 누르면 된다. 여러 기기 로그인을 허용한다 | 트랜잭션 하나다<br>한계: 틀린 횟수는 메모리에 있어 서버를 다시 켜면 0부터다 | `AuthApiTest.repeatedFailuresAreBlockedPerAddress` `AuthApiTest.wrongCredentialsAreIndistinguishable` |
| 토큰 갱신 | `AuthApiTest.concurrentRefreshHasOneWinner`<br>여러 탭: `AuthProvider.test.tsx`의 "sessions shared by several tabs" | 다시 로그인한다: `AuthApiTest.refreshRotatesAndRejectsReuse` | 트랜잭션 하나다 | `AuthApiTest.unknownRefreshTokenIsNotFound` |
| 로그아웃 | 갱신과: `AuthProvider.test.tsx`의 "sessions shared by several tabs" | `AuthApiTest.logoutIsNaturallyIdempotent` | UPDATE 하나다 | 리프레시 토큰을 가진 사람이 본인이다 |
| 비밀번호 재설정 | `AuthApiTest.concurrentWrongResetCodesRespectCheckCap` `AuthApiTest.loginRacingPasswordResetLeavesNoSession`<br>먼저 받아 둔 번호 교체: `AuthApiTest.resetDiscardsPendingPhoneChange` | 다시 누르면 409이고 비밀번호는 이미 바뀌었다: `AuthApiTest.resetTicketIsSingleUse` | 트랜잭션 하나다 | `AuthApiTest.resetRejectsSignupTicketWithItsOwnCode` `AuthApiTest.resetRevokesEverySessionOfThatMemberOnly`<br>한계: 재설정 전에 받은 액세스 토큰은 만료(24시간)까지 쓸 수 있다 |
| 인증번호 받기 | `PhoneVerificationApiTest.simultaneousIssuesAreRateLimited`<br>코드만: 확인과 겹치면 이전 번호는 어느 순서든 버린다 | `PhoneVerificationApiTest.newIssueSupersedesPrevious` | 트랜잭션 하나다 | `PhoneVerificationApiTest.changeRequiresCurrentPassword` `PhoneVerificationApiTest.passwordResetIssueDoesNotLeakAccountExistence`<br>한계: 남의 번호로 인증을 걸어 그 사람의 가입을 늦출 수 있다 |
| 인증번호 확인 | `PhoneVerificationApiTest.concurrentWrongCodesRespectCheckCap` `PhoneVerificationApiTest.changeLosesToConcurrentPhoneVerification` | `PhoneVerificationApiTest.checkCanBeRetriedAfterProviderFailure` `PhoneVerificationApiTest.reCheckDoesNotCallProvider` | 코드만: 횟수만 늘고 확인 전으로 남아 다시 누르면 된다 | `PhoneVerificationApiTest.changeCheckRejectsAnotherUser` `PhoneVerificationApiTest.wrongCodesExhaustTheCap` |
| 닉네임 변경 | `UserLostUpdateTest.spentPointsStaySpent` `UserLostUpdateTest.suspensionStaysInForce`<br>코드만: 같은 닉네임은 유니크 인덱스가 막는다 | `UserProfileApiTest.versionConflictChangesNothing` | 트랜잭션 하나다 | 대상이 늘 로그인한 본인이다 |
| 정산 계좌 연결 | 코드만: 같은 계좌번호는 유니크 인덱스가 하나로 만든다. 1원은 두 번 나갈 수 있다 | 코드만: 은행 응답을 잃으면 503이고, 받은 코드는 그대로 넣을 수 있다 | 코드만: 다시 연결하면 남은 행을 다시 쓴다 | `LinkedAccountApiTest.emptyStateIsTwoNulls` |
| 1원 인증 | `LinkedAccountApiTest.concurrentGuessesAreCappedAtFive` `LinkedAccountApiTest.concurrentVerificationsLeaveOneVerifiedAccount` | 코드만: 응답을 잃은 확인은 틀린 횟수에 세지 않는다 | 코드만: 인증 전으로 남고 옛 계좌는 그대로다. 다시 연결하면 된다 | `LinkedAccountApiTest.ownershipAndState` |
| 가입할 때 계좌 자동 연결 | 코드만: 회원 행을 잠가 인증된 계좌는 하나다 | `AutoLinkedAccountApiTest.signupSucceedsWhenProviderFails` | 한계: 다시 시도하지 않는다. 계좌가 없는 회원은 매물을 못 올린다 | 해당 없음 |
| 카드 등록 | `IdempotencyServiceTest.concurrentRequestReplaysCommittedWinner` | 다시 누름: `PaymentMethodApiTest.resendWithSameKeyIssuesOnce`<br>한계: 토스 응답을 잃으면 쓸 수 없는 카드가 목록에 남고, 다시 누르면 새로 발급한다. 청구는 없다 | 응답을 못 받은 때와 같다 | `PaymentMethodApiTest.listIsOwnerScopedAndFilterable` |
| 카드 교체 | `PaymentMethodApiTest.replacementDoesNotSwapTheKeyUnderAStartedPayment` `PaymentMethodApiTest.replacementOfACardRevokedMeanwhileIsRejected` | `PaymentMethodApiTest.unknownReplacementKeepsTheBillingKey` | `PaymentMethodApiTest.crashDuringReplacementKeepsTheOldCard` | `PaymentMethodApiTest.cannotReplaceOthersCard` |
| 카드 해지 | `PaymentMethodApiTest.concurrentRevocationsLeaveOneCardWhileSelling` `PaymentMethodApiTest.listingEligibilityWaitsForRevocation` `AgentMatchRaceTest.revocationAndClaimDoNotDeadlock` | 한계: 토스의 빌링키 삭제는 다시 시도하지 않는다. 우리 쪽은 이미 해지라 결제에 쓰이지 않는다 | 응답을 못 받은 때와 같다 | `PaymentMethodApiTest.revokePreconditions` |
| 결제 중에 미룬 카드 해지 | 코드만: 카드를 잠근 뒤 다시 본다 | 카드 해지와 같다 | `PaymentMethodApiTest.deferredRevocationIsFinishedAfterPaymentSettles` | 해당 없음 |
| 같은 요청 두 번 처리 막기(멱등키) | `IdempotencyServiceTest.concurrentRequestReplaysCommittedWinner` | `IdempotencyServiceTest.replaysStoredResponse` `IdempotencyServiceTest.doesNotStoreServerErrors` | `IdempotencyServiceTest.staleInProgressIsTakenOver` | `IdempotencyServiceTest.scopeIsPerUser` |
| 관리자 권한·판매 정지와 이미 받은 토큰 | 코드만: 정지와 매물 등록은 회원 행에서 줄을 선다 | 해당 없음 | 해당 없음 | `AdminReconciliationApiTest.revokedAdminLosesAccessImmediately` |
| 푸시 알림 기기 등록·해제 | `PushSubscriptionApiTest.goneResponseDoesNotDeleteReplacedSubscription`<br>한계: 같은 기기에서 앞 사람의 해제와 뒷사람의 등록이 겹치면 뒷사람 알림이 꺼질 수 있다 | `PushSubscriptionApiTest.reRegisterIsIdempotent`<br>로그아웃: `pushSubscription.test.ts` | 트랜잭션 하나다 | `PushSubscriptionApiTest.cannotUnregisterOthers` `AuthApiTest.tokenIssuedBeforeResetCannotRegisterPush` |
| 프로필 사진 | `UserLostUpdateTest.removedPhotoStaysRemoved`<br>한계: 삭제와 교체가 겹치면 새 사진이 지워질 수 있다 | `ProfileImageApiTest.replaceIssuesNewKeyAndRetiresOld` `ProfileImageApiTest.deleteIsIdempotent` | 한계: 옛 파일이 디스크에 남을 수 있다. 밖에서는 열리지 않는다 | `ProfileImageApiTest.uploadRequiresToken` |
| 후기 작성 | `ReviewApiTest.concurrentReviewsAreBothCountedInAverage`<br>코드만: 같은 주문 두 번은 유니크 인덱스가 막는다 | `ReviewApiTest.oneReviewPerOrder` | 트랜잭션 하나다 | `ReviewApiTest.onlyTheBuyerMayWrite` |
| 문자 알림 켜고 끄기 | 코드만: 회원·채널마다 한 줄이라 늦은 쪽은 409다 | `NotificationSettingApiTest.repeatedPatchUpdatesRatherThanDuplicates` | 트랜잭션 하나다 | 대상이 늘 로그인한 본인이다 |

## 4. 돈과 개인정보를 보여 주는 조회

읽기만 하므로 "남의 것이면"만 본다.

| 조회 | 확인하는 테스트 |
|---|---|
| 주문 상세 | `OrderStateApiTest.onlyPartiesCanRead` |
| 구매·판매 목록 | `OrderListApiTest.buyerSeesOnlyOwnOrders` `OrderListApiTest.sellerSeesOnlyOwnListingOrders` |
| 결제 조회 | `RefundExecutionTest.paymentDetailOwnership` |
| 분쟁 목록·상세 | `DisputeApiTest.buyerListsOwnDisputes` `DisputeApiTest.detailIsRoleFiltered` |
| 분쟁 증빙 파일 | `DisputeApiTest.downloadEvidence` |
| 관리자 목록 전부 | `PublicReadAccessTest.everyAdminEndpointRejectsMembers` |
| 포인트 내역 | `AccountHistoryApiTest.ledgerIsOwnerScopedAndPaged` |
| 제재 이력 | `AccountHistoryApiTest.onlyOwnerAndAdminMayRead` |
| 내 정보 | `PublicReadAccessTest.wildcardsDoNotLeakOwnResources` |
| 관리자의 회원 조회 | `UserProfileApiTest.adminSeesOwnerRepresentation` |
| 연결 계좌 | `LinkedAccountApiTest.emptyStateIsTwoNulls` |
| 카드 목록 | `PaymentMethodApiTest.listIsOwnerScopedAndFilterable` |
| 토큰 없이 열린 경로 전부 | `PublicReadAccessTest.everyOtherEndpointRequiresAToken` |

## 이 점검으로 고친 것

| 무엇이 잘못될 수 있었나 | 확인하는 테스트 |
|---|---|
| 비밀번호를 재설정해도, 그 전에 남이 받아 둔 번호 교체가 살아 있었다 | `AuthApiTest.resetDiscardsPendingPhoneChange` |
| 비밀번호를 재설정해도, 옛 로그인으로 그 회원의 알림을 받아 볼 기기를 등록할 수 있었다 | `AuthApiTest.tokenIssuedBeforeResetCannotRegisterPush` |
| 관리자 권한을 거둬도 받은 토큰으로 최대 24시간 관리자 일을 할 수 있었다 | `AdminReconciliationApiTest.revokedAdminLosesAccessImmediately` |
| 결과를 모르는 페널티를 확인하지 않고 다른 카드로 다시 청구했다 | `RefundExecutionTest.unknownPenaltyIsLookedUpBeforeChargingAnotherCard` |
| 서버가 오래 꺼져 있었으면 페널티와 환불을 다시 보내 보지도 않고 포기했다 | `RefundExecutionTest.longUnknownPenaltyIsRetriedBeforeGivingUp` `RefundExecutionTest.longUnknownRefundIsResentBeforeEscalation` |
| 결과 코드가 없는 은행 응답을 이체 성공으로 적었다 | `SsafyBankTransferGatewayTest.successWithoutResponseCodeIsUnknown` |
| 이체하는 사이 계좌를 바꾸면, 실패한 정산을 다시 보내지 않았다 | `SettlementExecutionTest.retriesWhenAccountWasReplacedDuringTheTransfer` |
| 카드를 바꾸는 사이 시작된 결제의 카드가 바뀔 수 있었다 | `PaymentMethodApiTest.replacementDoesNotSwapTheKeyUnderAStartedPayment` |
| 주문은 만들어졌는데 DB 응답만 끊기면 환불까지 만들었다 | `PaymentRecoveryTest.compensationLeavesCompletedOrderAlone` |
| 분쟁 판정이 다른 작업에 밀려 되돌아가면, 다시 눌러도 계속 409였다 | `DisputeApiTest.resolutionRolledBackByDeadlockCanBeRetriedWithTheSameKey` |
| 분쟁 접수가 실패해도 증빙 파일이 남았다 | `DisputeApiTest.rolledBackDisputeLeavesNoEvidenceFile` |
| 탭 여러 개가 함께 토큰을 갱신하면 로그아웃됐고, 로그아웃한 탭이 되살아날 수 있었다 | `AuthProvider.test.tsx` |
| 로그아웃할 때 서버가 답하지 않으면 그 기기로 알림이 계속 갔다 | `pushSubscription.test.ts` |

## 확인하지 않은 것

- 토스페이먼츠와 금융망은 흉내 낸 것으로 봤다. 실제 서버가 문서와 다르게 답하는 경우는 모른다. 같은 멱등키에 다른 카드를 실으면 토스가 어떻게 하는지도 확인하지 못했다.
- 브라우저로 눌러 본 점검이 아니다. 화면은 단위 테스트로만 봤다.
- 채팅, 알림함, 공연 정보와 찜, 좌석 구역, 티켓 사진 인식, 검색 챗봇은 돈·로그인을 바꾸지 않아 표에 넣지 않았다.

## 고칠 때

돈이나 로그인 상태를 바꾸는 기능을 더하면 여기에 한 행을 더하고 네 칸을 채운다. 채우지 못한 칸은 "코드만"이나 "한계"로 적는다.
