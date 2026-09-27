package com.getit.listing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 더치옥션 매물의 하락 파라미터. 스키마 정본은 docs/erd/getit-erd.md §3.7이다.
 *
 * <p>{@code listing}과 기본키를 공유한다. 별도 시퀀스를 두면 "매물 하나에 더치 조건 하나"를
 * DB가 보장하지 못한다.
 *
 * <p><b>가격 이력 테이블이 없다</b>({@code LIST-DUTCH-002}). 시작가·하락폭·간격·기산시각 네
 * 값이 곧 이력이고 현재가는 매번 계산한다. 그래서 시작한 뒤에는 이 네 값을 바꿀 수 없다
 * ({@code LIST-DUTCH-007}) — 바꾸면 이미 표시된 가격 곡선이 소급해 달라진다. 세터를 두지
 * 않은 이유가 그것이다.
 */
@Entity
@Table(name = "listing_dutch")
public class ListingDutch {

    @Id
    @Column(name = "listing_id", nullable = false)
    private Long listingId;

    @Column(name = "start_price", nullable = false)
    private int startPrice;

    @Column(name = "floor_price", nullable = false)
    private int floorPrice;

    @Column(name = "step_amount", nullable = false)
    private int stepAmount;

    @Column(name = "step_interval_min", nullable = false)
    private int stepIntervalMin;

    @Column(name = "step_interval_sec")
    private Integer stepIntervalSec;

    /** 하락 기산 시각. 판매자가 지정하며 미래일 수 있다. */
    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    protected ListingDutch() {
    }

    public static ListingDutch of(
            Long listingId, int startPrice, int floorPrice, int stepAmount, int stepIntervalMin,
            Instant startedAt) {

        return of(listingId, startPrice, floorPrice, stepAmount, stepIntervalMin, startedAt, null);
    }

    public static ListingDutch of(Long listingId, int startPrice, int floorPrice, int stepAmount,
            int stepIntervalMin, Instant startedAt, Integer stepIntervalSec) {
        ListingDutch dutch = new ListingDutch();
        dutch.stepIntervalSec = stepIntervalSec;
        dutch.listingId = listingId;
        dutch.startPrice = startPrice;
        dutch.floorPrice = floorPrice;
        dutch.stepAmount = stepAmount;
        dutch.stepIntervalMin = stepIntervalMin;
        dutch.startedAt = startedAt;
        return dutch;
    }

    /** 이미 하락이 시작됐는가. 시작 이후에는 파라미터 수정이 409다({@code LIST-DUTCH-007}). */
    public boolean hasStarted(Instant now) {
        return !now.isBefore(startedAt);
    }

    public Long getListingId() {
        return listingId;
    }

    public int getStartPrice() {
        return startPrice;
    }

    public int getFloorPrice() {
        return floorPrice;
    }

    public int getStepAmount() {
        return stepAmount;
    }

    public int getStepIntervalMin() {
        return stepIntervalMin;
    }

    public Integer getStepIntervalSec() {
        return stepIntervalSec;
    }

    /** 초 간격이 없는 기존 매물은 저장된 분 간격을 사용한다. */
    public long getIntervalSeconds() {
        return stepIntervalSec != null ? stepIntervalSec : stepIntervalMin * 60L;
    }

    public Instant getStartedAt() {
        return startedAt;
    }
}
