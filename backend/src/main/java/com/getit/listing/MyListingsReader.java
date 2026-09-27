package com.getit.listing;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.getit.listing.dto.ListingResponse.DutchResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class MyListingsReader {
    private final JdbcClient jdbc;
    private final CurrentUserProvider user;
    private final CursorCodec cursors;
    private final ObjectMapper mapper;
    public MyListingsReader(JdbcClient jdbc,CurrentUserProvider user,CursorCodec cursors,ObjectMapper mapper) { this.jdbc=jdbc; this.user=user; this.cursors=cursors; this.mapper=mapper; }

    @Transactional(readOnly=true)
    /**
     * @param rawStatuses 반복 파라미터와 쉼표 나열을 모두 받는다 — `OrderListService`가 주문
     *                    상태에 쓰는 방식과 같다. `판매 중` 탭이 "팔린 것 빼고 전부"를 물을 때
     *                    상태 어휘를 늘리지 않고 표현하는 방법이 열거뿐이라 필요해졌다.
     */
    public Page read(List<String> rawStatuses,String deleted,CursorPageRequest page) {
        List<String> statuses=rawStatuses==null?null:rawStatuses.stream()
                .flatMap(value->java.util.Arrays.stream(value.split(","))).map(String::trim).filter(v->!v.isEmpty()).toList();
        if(statuses!=null && !Set.of("AVAILABLE","RESERVED","PAYMENT_PENDING","SUSPENDED_BY_POLICY","SOLD").containsAll(statuses)) throw invalid("status");
        if(deleted!=null && !Set.of("true","false").contains(deleted)) throw invalid("deleted");
        Instant now=Instant.now();
        String sql="""
                SELECT l.*,p.id performance_id,p.title performance_title,p.poster_url,s.starts_at,
                 d.start_price,d.floor_price,d.step_amount,d.step_interval_min, d.step_interval_sec,d.started_at dutch_started_at,
                 CASE WHEN l.type='NORMAL' THEN l.price ELSE GREATEST(d.floor_price,d.start_price-d.step_amount*FLOOR(GREATEST(0,TIMESTAMPDIFF(SECOND,d.started_at,:now))/COALESCE(d.step_interval_sec,d.step_interval_min*60))) END unit_price
                FROM listing l JOIN performance_session s ON s.id=l.session_id JOIN performance p ON p.id=s.performance_id
                LEFT JOIN listing_dutch d ON d.listing_id=l.id
                WHERE l.seller_id=:user AND l.permanently_deleted_at IS NULL
                """;
        if(statuses!=null && !statuses.isEmpty()) sql+=" AND l.status IN (:statuses)";
        if(deleted!=null) sql+=Boolean.parseBoolean(deleted)?" AND l.deleted_at IS NOT NULL":" AND l.deleted_at IS NULL";
        if(page.hasCursor()) sql+=" AND (l.created_at<:created OR (l.created_at=:created AND l.id<:cursorId))";
        sql+=" ORDER BY l.created_at DESC,l.id DESC LIMIT :limit";
        var query=jdbc.sql(sql).param("user",user.requireUserId()).param("now",Utc.toDb(now)).param("limit",page.fetchSize());
        if(statuses!=null && !statuses.isEmpty()) query.param("statuses",statuses);
        if(page.hasCursor()) query.param("created",Utc.toDb(page.cursor().createdAt())).param("cursorId",page.cursor().id());
        List<Item> all=query.query((rs,n)->new Item(rs.getLong("id"),rs.getLong("performance_id"),rs.getString("performance_title"),rs.getString("poster_url"),
                Kst.at(Utc.fromDb(rs,"starts_at")),rs.getString("type"),rs.getInt("quantity"),rs.getString("seat_type"),rs.getString("seat_grade"),
                rs.getInt("face_value"),rs.getInt("unit_price"),ListingPricing.discountRate(rs.getInt("face_value"),rs.getInt("unit_price")),
                List.of(mapper.readValue(rs.getString("delivery"),String[].class)),rs.getString("status"),Kst.at(Utc.fromDb(rs,"deleted_at")),
                rs.getObject("reserved_buyer_id",Long.class),Kst.at(Utc.fromDb(rs,"reserved_until")),rs.getInt("version"),Kst.at(Utc.fromDb(rs,"created_at")),
                dutch(rs,now))).list();
        boolean hasNext=all.size()>page.limit();
        List<Item> items=hasNext?all.subList(0,page.limit()):all;
        Item last=items.isEmpty()?null:items.getLast();
        String next=hasNext?cursors.encode(new Cursor(last.createdAt().toInstant(),last.listingId())):null;
        return new Page(items,next,Kst.at(now));
    }

    /**
     * 자동인하 조건. 판매자가 자기 매물이 어디까지 내려갔고 다음에 언제 얼마가 되는지 알아야
     * 하는데 목록이 현재가 하나만 주고 있었다(`S15P21B105-225`).
     *
     * <p>다음 하락 시각·가격은 {@link ListingPricing}이 계산한다 — 홈 자동인하 구획·최근 매물·
     * 매물 상세가 쓰는 그 함수다. 여기서 다시 세지 않는다.
     *
     * <p>{@code LEFT JOIN}이라 일반 판매 매물은 전부 {@code null}이고, 그때 {@code started_at}도
     * {@code null}이므로 그것으로 가른다.
     */
    private static DutchResponse dutch(ResultSet rs,Instant now) throws SQLException {
        Instant startedAt=Utc.fromDb(rs,"dutch_started_at");
        if(startedAt==null) return null;
        ListingDutch d=ListingDutch.of(rs.getLong("id"),rs.getInt("start_price"),rs.getInt("floor_price"),
                rs.getInt("step_amount"),rs.getInt("step_interval_min"),startedAt,rs.getObject("step_interval_sec",Integer.class));
        return new DutchResponse(d.getStartPrice(),d.getFloorPrice(),d.getStepAmount(),d.getStepIntervalMin(),
                Kst.at(startedAt),Kst.at(ListingPricing.nextDropAt(d,now)),ListingPricing.nextUnitPrice(d,now),d.getStepIntervalSec());
    }

    private static ApiException invalid(String field) { return ApiException.validation(List.of(new FieldErrorItem(field,"INVALID_VALUE","허용된 값을 입력해 주세요."))); }
    public record Page(List<Item> items,String nextCursor,OffsetDateTime pricedAt) { }
    public record Item(Long listingId,Long performanceId,String performanceTitle,String posterUrl,OffsetDateTime sessionStartsAt,String type,int quantity,String seatType,String seatGrade,
            int faceValue,int currentUnitPrice,int discountRate,List<String> delivery,String status,OffsetDateTime deletedAt,Long reservedBuyerId,OffsetDateTime reservedUntil,int version,OffsetDateTime createdAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) DutchResponse dutch) { }
}
