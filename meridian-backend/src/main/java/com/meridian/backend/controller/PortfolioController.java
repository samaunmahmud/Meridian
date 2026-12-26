package com.meridian.backend.controller;

import com.meridian.backend.dto.ConcentrationResponse;
import com.meridian.backend.dto.BenchmarkResponse;
import com.meridian.backend.dto.MirrorResponse;
import com.meridian.backend.dto.BooksCheckResponse;
import com.meridian.backend.dto.DepositRequest;
import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderNoteRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.PerformanceResponse;
import com.meridian.backend.dto.PortfolioResponse;
import com.meridian.backend.dto.PortfolioSnapshotResponse;
import com.meridian.backend.dto.RebalanceResponse;
import com.meridian.backend.dto.ReplaceOrderRequest;
import com.meridian.backend.dto.RealReturnResponse;
import com.meridian.backend.dto.RiskResponse;
import com.meridian.backend.dto.SettlementResponse;
import com.meridian.backend.dto.StopCheckResponse;
import com.meridian.backend.dto.TargetsRequest;
import com.meridian.backend.dto.TaxReportResponse;
import com.meridian.backend.dto.TransactionResponse;
import com.meridian.backend.dto.WithdrawRequest;
import com.meridian.backend.model.User;
import com.meridian.backend.service.ConcentrationService;
import com.meridian.backend.service.BenchmarkService;
import com.meridian.backend.service.BooksCheck;
import com.meridian.backend.service.IdempotencyService;
import com.meridian.backend.service.MirrorService;
import com.meridian.backend.service.PerformanceService;
import com.meridian.backend.service.PortfolioService;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.RebalanceService;
import com.meridian.backend.service.RiskService;
import com.meridian.backend.service.SettlementService;
import com.meridian.backend.service.StopCheckService;
import com.meridian.backend.service.performance.RealReturnService;
import com.meridian.backend.service.TaxReportService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
public class PortfolioController {

    private final PortfolioService portfolioService;
    private final OrderService orderService;
    private final PerformanceService performanceService;
    private final BenchmarkService benchmarkService;
    private final RebalanceService rebalanceService;
    private final RiskService riskService;
    private final MirrorService mirrorService;
    private final SettlementService settlementService;
    private final IdempotencyService idempotency;
    private final BooksCheck booksCheck;
    private final TaxReportService taxReport;
    private final RealReturnService realReturnService;
    private final StopCheckService stopCheckService;
    private final ConcentrationService concentrationService;

    public PortfolioController(PortfolioService portfolioService, OrderService orderService, PerformanceService performanceService,
                               BenchmarkService benchmarkService, RebalanceService rebalanceService,
                               RiskService riskService, SettlementService settlementService,
                               IdempotencyService idempotency, BooksCheck booksCheck,
                               TaxReportService taxReport, MirrorService mirrorService,
                               RealReturnService realReturnService, StopCheckService stopCheckService,
                               ConcentrationService concentrationService) {
        this.realReturnService = realReturnService;
        this.concentrationService = concentrationService;
        this.stopCheckService = stopCheckService;
        this.portfolioService = portfolioService;
        this.orderService = orderService;
        this.performanceService = performanceService;
        this.benchmarkService = benchmarkService;
        this.rebalanceService = rebalanceService;
        this.riskService = riskService;
        this.settlementService = settlementService;
        this.idempotency = idempotency;
        this.booksCheck = booksCheck;
        this.taxReport = taxReport;
        this.mirrorService = mirrorService;
    }

    @GetMapping("/portfolio")
    public PortfolioResponse getPortfolio(@AuthenticationPrincipal User user) {
        PortfolioResponse valuation = portfolioService.getPortfolioValuation(user);
        return valuation.withAmountPutIn(benchmarkService.amountPutIn(user));
    }

    @GetMapping("/portfolio/history")
    public List<PortfolioSnapshotResponse> getPortfolioHistory(@AuthenticationPrincipal User user,
                                                               @RequestParam(required = false) Integer points,
                                                               @RequestParam(required = false) String range) {
        return benchmarkService.withAmountPutIn(user, portfolioService.getPortfolioHistory(user, points, range));
    }

    @GetMapping("/portfolio/performance")
    public PerformanceResponse getPerformance(@AuthenticationPrincipal User user) {
        return performanceService.getPerformance(user);
    }

    @GetMapping("/portfolio/benchmark")
    public BenchmarkResponse getBenchmark(@AuthenticationPrincipal User user, @RequestParam String symbol,
                                          @RequestParam(required = false) String range,
                                          @RequestParam(required = false) Integer points) {
        return benchmarkService.compare(user, symbol, range, points);
    }

    /**
     * What the money earned, which is a different question from how the investments did.
     *
     * <p>{@code symbol} names a benchmark to run the same cash flows through, on the same days. That
     * pairing is the only fair comparison of the two, and leaving it out gives the investor's own
     * figures alone.
     */
    @GetMapping("/portfolio/real-return")
    public RealReturnResponse getRealReturn(@AuthenticationPrincipal User user,
                                            @RequestParam(required = false) String symbol) {
        return realReturnService.realReturn(user, symbol);
    }

    /**
     * What the portfolio owns once the funds in it are opened up.
     *
     * <p>Shares are floors and the effective number of holdings is a range, because published
     * constituent lists are partial. See {@code LookThrough}.
     */
    @GetMapping("/portfolio/concentration")
    public ConcentrationResponse concentration(@AuthenticationPrincipal User user) {
        return concentrationService.look(user);
    }

    /**
     * Whether the stops on the open orders are far enough away to survive each share's own movement.
     *
     * <p>{@code days} is the holding period the figures are quoted over; twenty by default, which is
     * about a trading month.
     */
    @GetMapping("/portfolio/stops")
    public StopCheckResponse getStopCheck(@AuthenticationPrincipal User user,
                                          @RequestParam(required = false) Integer days) {
        return stopCheckService.check(user, days);
    }

    @GetMapping("/portfolio/risk")
    public RiskResponse getRisk(@AuthenticationPrincipal User user, @RequestParam(required = false) String symbol,
                                @RequestParam(required = false) String range) {
        return riskService.report(user, symbol, range);
    }

    /**
     * What your own trade log says about how you trade: the disposition effect, measured.
     *
     * <p>Every other paper platform reports the score. This reports the behaviour, which is the
     * thing a simulator is actually able to teach you.
     */
    @GetMapping("/portfolio/mirror")
    public MirrorResponse getMirror(@AuthenticationPrincipal User user) {
        return mirrorService.report(user);
    }

    // What the cash is really worth once settlement is taken into account, and where the history spent money
    // that had not arrived yet. Read-only: nothing here holds an order up.
    @GetMapping("/portfolio/settlement")
    public SettlementResponse getSettlement(@AuthenticationPrincipal User user) {
        return settlementService.report(user);
    }

    @GetMapping("/portfolio/rebalance")
    public RebalanceResponse getRebalancePlan(@AuthenticationPrincipal User user) {
        return rebalanceService.getPlan(user);
    }

    // Replaces every target at once; returns the plan for the new targets.
    @PutMapping("/portfolio/targets")
    public RebalanceResponse setTargets(@RequestBody TargetsRequest request, @AuthenticationPrincipal User user) {
        return rebalanceService.setTargets(user, request);
    }

    @PostMapping("/portfolio/deposit")
    public TransactionResponse deposit(@RequestBody DepositRequest request, @AuthenticationPrincipal User user,
                                       @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        return idempotency.once(user, key, "portfolio deposit", request, TransactionResponse.class,
                () -> portfolioService.deposit(request.amount(), user));
    }

    @PostMapping("/portfolio/withdraw")
    public TransactionResponse withdraw(@RequestBody WithdrawRequest request, @AuthenticationPrincipal User user,
                                       @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        return idempotency.once(user, key, "portfolio withdraw", request, TransactionResponse.class,
                () -> portfolioService.withdraw(request.amount(), user));
    }

    // Whether every balance equals what its history adds up to.
    @GetMapping("/portfolio/books")
    public BooksCheckResponse checkBooks(@AuthenticationPrincipal User user) {
        return booksCheck.check(user);
    }

    // UK capital gains for a tax year such as 2026-27 (the current one by default).
    @GetMapping("/portfolio/tax")
    public TaxReportResponse getTaxReport(@AuthenticationPrincipal User user, @RequestParam(required = false) String year) {
        return taxReport.report(user, year);
    }

    @GetMapping("/portfolio/transactions")
    public List<TransactionResponse> getTransactions(@AuthenticationPrincipal User user) {
        return portfolioService.getTransactionHistory(user);
    }

    @PostMapping("/orders")
    public OrderResponse placeOrder(@RequestBody OrderRequest request, @AuthenticationPrincipal User user,
                                    @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        return idempotency.once(user, key, "place order", request, OrderResponse.class,
                () -> orderService.placeOrder(request, user));
    }

    @GetMapping("/orders")
    public List<OrderResponse> getOrders(@AuthenticationPrincipal User user) {
        return orderService.getOrderHistory(user);
    }

    @GetMapping("/orders/open")
    public List<OrderResponse> getOpenOrders(@AuthenticationPrincipal User user) {
        return orderService.getOpenOrders(user);
    }

    // Replaces a pending order with one on the new terms; the response is the new order.
    @PutMapping("/orders/{id}")
    public OrderResponse replaceOrder(@PathVariable Long id, @RequestBody ReplaceOrderRequest request,
                                      @AuthenticationPrincipal User user,
                                      @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        return idempotency.once(user, key, "replace order " + id, request, OrderResponse.class,
                () -> orderService.replaceOrder(id, request, user));
    }

    @PutMapping("/orders/{id}/note")
    public OrderResponse setNote(@PathVariable Long id, @RequestBody OrderNoteRequest request,
                                 @AuthenticationPrincipal User user) {
        return orderService.setNote(id, request.note(), user);
    }

    @DeleteMapping("/orders/{id}")
    public void cancelOrder(@PathVariable Long id, @AuthenticationPrincipal User user) {
        orderService.cancelOrder(id, user);
    }
}
