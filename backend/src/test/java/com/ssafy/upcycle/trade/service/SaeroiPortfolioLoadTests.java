package com.ssafy.upcycle.trade.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ssafy.upcycle.common.exception.BusinessException;
import com.ssafy.upcycle.material.dto.MaterialQuantityUnit;
import com.ssafy.upcycle.material.entity.Material;
import com.ssafy.upcycle.material.entity.MaterialBalance;
import com.ssafy.upcycle.material.entity.MaterialRootOrigin;
import com.ssafy.upcycle.material.entity.MaterialType;
import com.ssafy.upcycle.material.repository.MaterialBalanceRepository;
import com.ssafy.upcycle.material.repository.MaterialRepository;
import com.ssafy.upcycle.trade.TradeErrorCode;
import com.ssafy.upcycle.trade.dto.ListingRegisterRequest;
import com.ssafy.upcycle.trade.dto.TradeCreateRequest;
import com.ssafy.upcycle.trade.entity.PaymentMethod;
import com.ssafy.upcycle.trade.repository.MaterialListingRepository;
import com.ssafy.upcycle.trade.repository.MaterialTradeRepository;
import com.ssafy.upcycle.user.entity.User;
import com.ssafy.upcycle.user.entity.UserRole;
import com.ssafy.upcycle.user.entity.UserWallet;
import com.ssafy.upcycle.user.repository.UserRepository;
import com.ssafy.upcycle.user.repository.UserWalletRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PORTFOLIO_LAB_URL", matches = "jdbc:mysql:.*")
class SaeroiPortfolioLoadTests {
    @Autowired private TradeCommandService trades;
    @Autowired private ListingCommandService listings;
    @Autowired private MaterialListingRepository listingRows;
    @Autowired private MaterialTradeRepository tradeRows;
    @Autowired private UserRepository users;
    @Autowired private UserWalletRepository wallets;
    @Autowired private MaterialRepository materials;
    @Autowired private MaterialBalanceRepository balances;
    @Autowired private JdbcTemplate db;

    private record Attempt(String result, double ms) {}

    @Test
    void purchaseReservationsRemainConsistentUnderHotAndShardedListings() throws Exception {
        long seller = user(0, UserRole.SUPPLIER);
        List<Long> buyerIds = new ArrayList<>();
        for (int i = 1; i <= 32; i++) buyerIds.add(user(i, UserRole.BRAND));
        exercise(seller, buyerIds, 8, "hot", 0, 16);
        for (int clients : List.of(1, 8, 32)) {
            for (int round = 1; round <= 3; round++) {
                String first = round % 2 == 1 ? "hot" : "split";
                exercise(seller, buyerIds, clients, first, round, 96);
                exercise(seller, buyerIds, clients, first.equals("hot") ? "split" : "hot", round, 96);
            }
        }
    }

    private void exercise(long seller, List<Long> buyers, int clients, String shape, int round, int requests)
            throws Exception {
        int size = shape.equals("hot") ? 1 : 8;
        int requestsPerListing = requests / size;
        long reservePerListing = requestsPerListing * 1000L / 2;
        List<Long> listingIds = new ArrayList<>();
        for (int listing = 0; listing < size; listing++) {
            String code = "MAT-" + (100000 + clients * 1000 + round * 100 + size * 9 + listing);
            Material material = materials.save(Material.register(code, MaterialType.DENIM, MaterialRootOrigin.WASTE,
                    "fixture material", null, "A", reservePerListing, null, null, seller));
            balances.save(MaterialBalance.of(material.getId(), seller, wallet(0), reservePerListing));
            listingIds.add(listings.register(seller, new ListingRegisterRequest(material.getId(),
                    reservePerListing, MaterialQuantityUnit.G, 1000L)).listingId());
        }

        long waitStart = counter("Innodb_row_lock_waits");
        long waitTimeStart = counter("Innodb_row_lock_time");
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(clients);
        long elapsed;
        var attempts = new ArrayList<Attempt>();
        try (var pool = Executors.newFixedThreadPool(clients)) {
            var queue = new ArrayList<java.util.concurrent.Future<Attempt>>();
            for (int i = 0; i < requests; i++) {
                long buyer = buyers.get(i % clients);
                long listing = listingIds.get(i % size);
                queue.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start timed out");
                    return attempt(buyer, listing);
                }));
            }
            assertThat(ready.await(8, TimeUnit.SECONDS)).isTrue();
            long now = System.nanoTime();
            start.countDown();
            for (var future : queue) attempts.add(future.get(45, TimeUnit.SECONDS));
            elapsed = System.nanoTime() - now;
        }

        long success = attempts.stream().filter(a -> a.result.equals("OK")).count();
        long rejected = attempts.stream().filter(a -> a.result.equals("QUANTITY")).count();
        long waiting = counter("Innodb_row_lock_waits") - waitStart;
        long waitMs = counter("Innodb_row_lock_time") - waitTimeStart;
        System.out.printf(Locale.ROOT, "LOADGROUP,%s,%d,%d,%d,%d,%d,%.3f,%d,%d%n", shape,
                clients, round, requests, success, rejected, elapsed / 1e6, waiting, waitMs);
        for (var item : attempts) {
            System.out.printf(Locale.ROOT, "LOADROW,%s,%d,%d,%s,%.4f%n",
                    shape, clients, round, item.result, item.ms);
        }
        assertThat(success).isEqualTo(requests / 2);
        assertThat(rejected).isEqualTo(requests / 2);
        for (long listing : listingIds) {
            assertThat(listingRows.findById(listing).orElseThrow().getAvailableQuantity()).isZero();
            assertThat(tradeRows.findAllByListingId(listing)).hasSize(requestsPerListing / 2);
        }
    }

    private Attempt attempt(long buyer, long listing) {
        long start = System.nanoTime();
        String outcome = "OK";
        try {
            trades.create(buyer, new TradeCreateRequest(listing, 1000L, MaterialQuantityUnit.G,
                    PaymentMethod.MOCK, "fixture", "010-9000-9000", "00000", "fixture address", "1"));
        } catch (BusinessException failure) {
            var code = failure.getErrorCode();
            outcome = code == TradeErrorCode.LISTING_QUANTITY_EXCEEDS_AVAILABLE
                    || code == TradeErrorCode.LISTING_NOT_ON_SALE ? "QUANTITY" : "DOMAIN:" + code.code();
        } catch (RuntimeException failure) {
            outcome = "ERROR:" + failure.getClass().getSimpleName();
        }
        return new Attempt(outcome, (System.nanoTime() - start) / 1e6);
    }

    private long counter(String name) {
        return db.queryForObject("SHOW GLOBAL STATUS LIKE '" + name + "'", (row, index) -> row.getLong(2));
    }

    private long user(int index, UserRole role) {
        long user = users.save(User.register("load-" + index + "@example.invalid", "{noop}placeholder",
                "load", String.format("010-9000-%04d", index), role)).getId();
        wallets.save(UserWallet.link(user, wallet(index), 31221L));
        return user;
    }

    private static String wallet(int index) {
        return String.format("0x%040x", index + 1);
    }
}
