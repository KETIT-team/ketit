/**
 * 영역 간 접점. 세 영역이 서로의 테이블에 직접 쓰지 않고 이 인터페이스로만 넘나든다.
 *
 * <h2>규칙</h2>
 * <ol>
 *   <li><b>테이블 쓰기 소유자는 영역마다 한 명이다.</b> 남의 테이블은 여기 선언된 인터페이스로만
 *       건드린다. {@code listing.status}에 직접 UPDATE 하는 코드가 두 영역에 생기면
 *       그 순간 상태 전이 규칙이 두 벌이 된다.</li>
 *   <li><b>엔티티를 경계 너머로 넘기지 않는다.</b> 식별자와 값 타입만 오간다. 그래야 한쪽이
 *       엔티티 구조를 바꿔도 다른 쪽이 안 깨진다.</li>
 *   <li><b>시그니처 변경은 협의 신호다.</b> 여기 있는 메서드 모양을 바꾸려면 호출하는 쪽과
 *       먼저 이야기한다. 구현체는 각자 영역 패키지에 둔다.</li>
 * </ol>
 *
 * <h2>구현 주체와 호출자</h2>
 * <table>
 *   <caption>접점 목록</caption>
 *   <tr><th>인터페이스</th><th>구현</th><th>호출</th></tr>
 *   <tr><td>{@link com.getit.contract.ListingStateService}</td><td>BE-2</td><td>BE-3</td></tr>
 *   <tr><td>{@link com.getit.contract.ChatRoomService}</td><td>BE-3</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.PriceOfferService}</td><td>BE-3</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.CardPaymentGateway}</td><td>BE-1</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.NotificationService}</td><td>BE-1</td><td>BE-2, BE-3</td></tr>
 *   <tr><td>{@link com.getit.contract.SellerSanctionService}</td><td>BE-1</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.PointService}</td><td>BE-1</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.CancellationPenaltyService}</td><td>BE-1</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.BankTransferGateway}</td><td>BE-1</td><td>BE-2</td></tr>
 *   <tr><td>{@link com.getit.contract.AccountAuthGateway}</td><td>BE-1</td><td>BE-1</td></tr>
 *   <tr><td>{@link com.getit.contract.PushDeviceRegistry}</td><td>BE-1(알림)</td><td>BE-1(계정)</td></tr>
 * </table>
 *
 * <h2>구현이 없는 접점은 스텁이 채운다</h2>
 * 구현이 없는 동안 {@code com.getit.contract.stub.ContractStubConfig}가 호출 시
 * {@link java.lang.UnsupportedOperationException}을 던지는 임시 빈을 채운다. 덕분에 세 영역이
 * 서로를 기다리지 않고 컴파일되는 상태로 동시에 진행할 수 있다. 실제 구현이 {@code @Service}로
 * 들어오면 {@code @ConditionalOnMissingBean}으로 스텁이 물러난다 —
 * {@link com.getit.contract.NotificationService}가 그렇게 교체됐다.
 *
 * <p>진짜 구현을 {@code @Service}로 만들면 임시 빈은 자동으로 물러난다
 * ({@code @ConditionalOnMissingBean}). 스텁을 손으로 지울 필요가 없다.
 */
package com.getit.contract;
