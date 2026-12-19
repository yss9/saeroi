package com.ssafy.upcycle;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ssafy.upcycle.common.security.jwt.JwtTokenService;
import com.ssafy.upcycle.material.repository.MaterialBalanceRepository;
import com.ssafy.upcycle.material.repository.MaterialLockRepository;
import com.ssafy.upcycle.material.repository.MaterialRepository;
import com.ssafy.upcycle.processing.repository.ProcessingRequestInputRepository;
import com.ssafy.upcycle.processing.repository.ProcessingRequestRepository;
import com.ssafy.upcycle.trade.repository.MaterialListingRepository;
import com.ssafy.upcycle.trade.repository.MaterialTradeRepository;
import com.ssafy.upcycle.trade.repository.TradeShippingRepository;
import com.ssafy.upcycle.user.entity.UserRole;
import com.ssafy.upcycle.user.entity.UserWallet;
import com.ssafy.upcycle.user.repository.CompanyProfileRepository;
import com.ssafy.upcycle.user.repository.UserRepository;
import com.ssafy.upcycle.user.repository.UserWalletRepository;
import com.ssafy.upcycle.user.geolocation.AddressGeocoder;
import com.ssafy.upcycle.user.geolocation.GeoCoordinates;
import java.math.BigDecimal;
import java.util.List;
import com.ssafy.upcycle.blockchain.ScriptedReceiptClient;
import com.ssafy.upcycle.blockchain.service.ProcessingReceiptVerifier;
import com.ssafy.upcycle.blockchain.service.ProcessingReceiptVerifier.Action;
import com.ssafy.upcycle.blockchain.service.ProcessingReceiptVerifier.VerifiedReceipt;
import com.ssafy.upcycle.evidence.entity.*;
import com.ssafy.upcycle.evidence.repository.EvidenceFileRepository;
import static org.mockito.ArgumentMatchers.*;

import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * <b>Role 별로 자기 여정을 끝까지 걸을 수 있는가.</b>
 *
 * <p>기존 테스트는 전부 도메인 단위다 — 소재는 소재만, 거래는 거래만 본다. 그래서 각각은
 * 통과하는데 <b>이어 붙이면 끊기는</b> 자리가 보이지 않는다. 실제로 그렇게 놓친 것이 있었다:
 * 소재 등록이 보유 행을 만들지 않아 <b>등록한 소재를 팔 수 없었다.</b> 소재 테스트는 저장까지만
 * 보고, 마켓 테스트는 보유 행을 직접 만들어 두고 판매 등록을 봐서 양쪽 다 통과했다.
 *
 * <p>그래서 이 파일은 도메인이 아니라 <b>사람</b>을 따라간다. 공급자가 가입해서 물건을 팔고,
 * 브랜드가 사서 받고, 가공업체가 의뢰를 보는 하나의 이야기를 API 로만 걷는다. 시드 SQL 로
 * 중간 상태를 채워 넣지 않는 것이 핵심이다 — 채워 넣는 순간 무엇이 서버가 만든 것이고
 * 무엇이 시드가 만든 것인지 구분이 사라진다.
 *
 * <h2>여기 없는 것이 곧 없는 기능이다</h2>
 *
 * <p>회원가입·로그인이 시드로 대체되어 있는 것은 <b>API 가 없기 때문</b>이고, CONSUMER 와
 * ADMIN 의 여정이 비어 있는 것도 같은 이유다. 이 테스트가 커버하지 못하는 범위가 곧 지금
 * 구현되지 않은 범위이며, 기능이 붙을 때마다 여기에 한 단계씩 늘어나야 한다.
 *
 * <p>{@code @Transactional} 을 붙이지 않았다. 각 요청이 별도 트랜잭션에서 커밋한 상태를
 * 다음 요청이 보는 것이 실제 흐름이고, 한 트랜잭션에 묶으면 커밋되지 않은 상태로 통과하는
 * 테스트가 된다. 대신 앞뒤로 직접 정리한다.
 */
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="journey.run", matches="true")
@SpringBootTest(properties={"app.storage.root=target/journey-refined-files","app.blockchain.chain-id=31337","app.blockchain.material-token-address=0x1111111111111111111111111111111111111111","app.blockchain.marketplace-address=0x2222222222222222222222222222222222222222","app.blockchain.processing-registry-address=0x3333333333333333333333333333333333333333"})
@AutoConfigureMockMvc(print=org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@Tag("slow")
@DisplayName("Role 별 사용자 여정")
class RefinedJourneyTests {

    private static final String SUPPLIER_WALLET = "0xa11ce00000000000000000000000000000000001";
    private static final String BRAND_WALLET = "0xb0b0000000000000000000000000000000000002";
    private static final String PROCESSOR_WALLET = "0xc0de000000000000000000000000000000000003";
    private static final long SSAFY_CHAIN_ID = 31221L;
    private static final String PASSWORD = "Test1!" + java.util.UUID.randomUUID().toString().substring(0, 10);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenService jwtTokenService;

    @MockitoBean private AddressGeocoder addressGeocoder;

    @Autowired private UserRepository userRepository;
    @Autowired private UserWalletRepository walletRepository;
    @Autowired private CompanyProfileRepository companyProfileRepository;
    @Autowired private MaterialRepository materialRepository;
    @Autowired private MaterialBalanceRepository balanceRepository;
    @Autowired private MaterialLockRepository lockRepository;
    @Autowired private MaterialListingRepository listingRepository;
    @Autowired private MaterialTradeRepository tradeRepository;
    @Autowired private TradeShippingRepository shippingRepository;
    @Autowired private ProcessingRequestRepository processingRequestRepository;
    @Autowired private ProcessingRequestInputRepository processingInputRepository;

    private String supplier;
    private String brand;
    private String processor;
    private String consumer;
    private Long processorId;

    /**
     * <b>가입부터 시작한다.</b> 계정을 리포지토리로 직접 만들지 않는다 — 그러면 회원가입이
     * 깨져도 이 테스트는 통과한다. 실제 사용자는 화면에서 가입하고 로그인해서 들어온다.
     *
     * <p>지갑만 리포지토리로 붙인다. 지갑 등록은 서명이 필요한 경로라
     * ({@code POST /api/v1/wallets} 가 nonce·서명을 요구한다) 테스트에서 재현하려면
     * 개인키로 서명해야 하고, 그 경로는 {@code WalletControllerTests} 가 이미 본다.
     */

    void setUp() throws Exception {
        when(addressGeocoder.geocode(anyString())).thenReturn(new GeoCoordinates(
                new BigDecimal("37.5012345"), new BigDecimal("127.0123456")));
        supplier = signUpBusinessAndLogin("journey-supplier@test", UserRole.SUPPLIER, SUPPLIER_WALLET);
        brand = signUpBusinessAndLogin("journey-brand@test", UserRole.BRAND, BRAND_WALLET);
        processor = signUpBusinessAndLogin("journey-processor@test", UserRole.PROCESSOR, PROCESSOR_WALLET);
        processorId = userRepository.findByEmail("journey-processor@test").orElseThrow().getId();

    }





    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    private int group;
    private final java.nio.file.Path output = java.nio.file.Path.of(System.getProperty("journey.out", "target/journey"));
    private String variant;
    private int repeat;
    private long material, registered, listing, trade;
    private String roleEmail(String role) { return "journey-" + role + "@test"; }
    private long owner(String role) { return userRepository.findByEmail(roleEmail(role)).orElseThrow().getId(); }
    private long held(long id, String role) {
        return balanceRepository.findByMaterialIdAndOwnerId(id, owner(role))
            .map(com.ssafy.upcycle.material.entity.MaterialBalance::getQuantity).orElse(0L);
    }
    private static void eq(long expected, long actual) { org.junit.jupiter.api.Assertions.assertEquals(expected, actual); }

    private JsonNode api(String step, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
                         String session, Object body) throws Exception {
        req.header(HttpHeaders.AUTHORIZATION, session);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(json(body));
        long t = System.nanoTime();
        var response = mockMvc.perform(req).andReturn().getResponse();
        double ms = (System.nanoTime()-t)/1e6;
        var envelope = objectMapper.readTree(response.getContentAsByteArray());
        Map<String,Object> row = new java.util.LinkedHashMap<>();
        row.put("phase",repeat==0?"warmup":"measure"); row.put("variant",variant); row.put("repeat",repeat);
        row.put("step",step); row.put("http",response.getStatus()); row.put("code",envelope.path("code").asText()); row.put("ms",ms);
        row.put("material",material); row.put("listing",listing); row.put("trade",trade);
        var data = envelope.path("data");
        for(String field : List.of("requestId","jobId","fee","stockQuantity","productModelId","productionBatchId","materialId","listingId","tradeId","status","totalPrice","availableQuantity","totalQuantity","quantity"))
            if(data.has(field)) row.put("response_"+field,data.path(field));
        if (data.isArray() && data.size()>0) row.put("response_first", data.get(0).path("available"));
        record(row);
        eq(step.equals("processing_request") ? 201 : 200,response.getStatus());
        if((step.equals("browse")||step.equals("detail")) && variant.equals("linked") && repeat==1)
            java.nio.file.Files.writeString(output.resolve(step+".json"),json(envelope));
        return data;
    }
    private void record(Map<String,?> row) throws Exception {
        java.nio.file.Files.writeString(output.resolve("events.jsonl"),json(row)+"\n",java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
    }
    private void db(String stage) throws Exception {
        Map<String,Object> row = new java.util.LinkedHashMap<>();
        row.put("phase",repeat==0?"warmup":"measure"); row.put("variant",variant); row.put("repeat",repeat); row.put("db",stage);
        row.put("registered_material",registered); row.put("material",material); row.put("listing",listing); row.put("trade",trade);
        row.put("supplier_g",held(material,"supplier")); row.put("brand_g",held(material,"brand"));
        if(listing>0) row.put("remaining_listing_g",listingRepository.findById(listing).orElseThrow().getAvailableQuantity());
        if(trade>0) {
            var entry=tradeRepository.findById(trade).orElseThrow();
            row.put("trade_state",entry.getStatus()); row.put("total_krw",entry.getTotalPrice());
            eq(material,entry.getMaterialId()); eq(listing,entry.getListingId());
            eq(owner("brand"),entry.getBuyerId()); eq(owner("supplier"),entry.getSellerId());
        }
        record(row);
    }
    private long fixture() {
        var registeredMaterial = com.ssafy.upcycle.material.entity.Material.register("FIX-"+group,
            com.ssafy.upcycle.material.entity.MaterialType.DENIM,com.ssafy.upcycle.material.entity.MaterialRootOrigin.WASTE,
            "Journey denim",null,"A",30_000L,null,null,owner("supplier"));
        long id = materialRepository.save(registeredMaterial).getId();
        balanceRepository.save(com.ssafy.upcycle.material.entity.MaterialBalance.of(id,owner("supplier"),SUPPLIER_WALLET,30_000));
        return id;
    }


    @Autowired private ScriptedReceiptClient chain;
    @Autowired private EvidenceFileRepository evidenceFiles;
    @MockitoBean private ProcessingReceiptVerifier receiptVerifier;
    @MockitoBean private com.ssafy.upcycle.blockchain.service.ProcessingChainTxFinder txFinder;
    @MockitoBean private com.ssafy.upcycle.blockchain.service.ChainOrderStatusReader chainOrders;
    private final List<String> purposes=List.of("CLEANING","DISASSEMBLY","SORTING");
    private void configureChain() {
        when(chainOrders.canRead()).thenReturn(true);
        when(chainOrders.alreadyShipped(anyLong())).thenReturn(true);
        when(chainOrders.alreadyReceived(anyLong())).thenReturn(true);
                when(receiptVerifier.verifyReceipt(anyString(), anyLong(), anyString(), any(), nullable(String.class), anyInt()))
                .thenAnswer(invocation -> {
                    Action action = invocation.getArgument(3);
                    long jobId = invocation.getArgument(1);
                    int count = invocation.getArgument(5);
                    if (action == Action.RECEIVE) {
                        return new VerifiedReceipt(2, 2000 + jobId, null, List.of());
                    }
                    if (action == Action.APPROVE) {
                        java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
                        for (int index = 0; index < count; index++) ids.add(9001L + index);
                        return new VerifiedReceipt(4, null, null, ids);
                    }
                    return new VerifiedReceipt(3, null, invocation.getArgument(4), List.of());
                });

    }
    private String hash(long job,int step) { return "0x"+String.format("%064x",job*10+step); }
    private Long photo(long job,EvidenceType type) {
        return evidenceFiles.save(EvidenceFile.record(EvidenceReferenceType.PROCESSING_JOB,job,"processing/"+type+job+".jpg",
            "0x"+"a".repeat(64),type,processorId)).getId();
    }
    private long processAndReturn(long job) throws Exception {
        String registry="0x"+"3".repeat(40);
        for(int step=1;step<=4;step++)
            chain.expectFor(hash(job,step),registry,step==1||step==4?BRAND_WALLET:PROCESSOR_WALLET);
        String route="/api/v1/processing-jobs/{id}";
        api("process_payment_ready",post(route+"/payment",job),brand,null);
        api("process_payment_confirm",post(route+"/payment/confirm",job),brand,Map.of("pgToken","local-only"));
        api("process_chain_link",post(route+"/chain",job),brand,Map.of("onChainId",job,"chainLockId",1000+job,"txHash",hash(job,1),"blockNumber",1));
        api("processor_accept",patch(route+"/accept",job),processor,null);
        api("brand_dispatch",post(route+"/shipment",job),brand,null);
        photo(job,EvidenceType.BEFORE_PHOTO);
        api("processor_receive",patch(route+"/receive",job),processor,Map.of("txHash",hash(job,2)));
        api("processor_begin",post(route+"/start",job),processor,null);
        photo(job,EvidenceType.AFTER_PHOTO);
        var result=api("result_submit",post(route+"/result",job),processor,Map.of("outputs",List.of(Map.of("materialType","DENIM",
            "name","Refined denim","grade","A","gradeReason","local inspection","quantity",9000)),"evidenceHash","0x"+"a".repeat(64),
            "manifestUrl","https://example.test/manifest.json"));
        eq(1000,result.path("lossQuantity").asLong());
        api("return_ship",patch(route+"/return/ship",job),processor,Map.of("carrier","local","trackingNumber","RETURN-"+job,
            "evidenceFileId",photo(job,EvidenceType.INVOICE),"txHash",hash(job,3)));
        var receipt=api("return_receive",post(route+"/return/receive",job),brand,Map.of("txHash",hash(job,4)));
        org.junit.jupiter.api.Assertions.assertEquals("CONFIRMED",receipt.path("status").asText());
        long child=jdbc.queryForObject("select output_material_id from processing_output where processing_job_id=?",Long.class,job);
        eq(material,jdbc.queryForObject("select parent_material_id from material_lineage where child_material_id=?",Long.class,child));
        return child;
    }

    @Autowired private com.ssafy.upcycle.common.storage.FileStorageService storage;
    @Test void branch() throws Exception {
        java.nio.file.Files.createDirectories(output);
        for(repeat=1;repeat<=3;repeat++) {
                            try(var connection=jdbc.getDataSource().getConnection()) {
                    if(!connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"))
                        throw new IllegalStateException("requires disposable H2");
                }
                jdbc.execute("SET REFERENTIAL_INTEGRITY FALSE");
                try {
                    for (String table : jdbc.queryForList("select table_name from information_schema.tables where table_schema='public' and table_type='BASE TABLE'",String.class))
                        jdbc.execute("DELETE FROM \""+table+"\"");
                } finally { jdbc.execute("SET REFERENTIAL_INTEGRITY TRUE"); }

            group=repeat;variant="refined_to_product";setUp(); configureChain();
            material=registerMaterial(supplier,"Journey denim",30L);registered=material;
            listing=createListing(supplier,material,30L,4000L);trade=createTrade(brand,listing,10L);
            payFor(brand,trade);ship(supplier,trade);
            api("receive",post("/api/v1/trades/{id}/receive/confirm",trade),brand,null);db("received");
            eq(10000,held(material,"brand"));
            api("processor_profile",org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/processors/me/profile"),
                processor,Map.of("region","test"));
            api("processor_capabilities",org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/processors/me/capabilities"),
                processor,Map.of("capabilities",purposes.stream().map(p->Map.of("materialType","DENIM","processType",p,"dailyCapacity",10000,"pricePerKg",1200)).toList()));
            var req=api("processing_request",post("/api/v1/processing-requests"),brand,Map.of("materialId",material,"processorId",processorId,
                "quantity",10000,"processTypes",purposes));
            eq(material,req.get("materialId").asLong());eq(36000,req.get("fee").asLong());
            eq(0,available(api("after_processing_reservation",get("/api/materials/me"),brand,null),material));
            long child = processAndReturn(req.get("jobId").asLong());
            eq(0,held(material,"brand"));eq(9000,held(child,"brand"));
            byte[] bytes="synthetic".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String key=storage.store(new com.ssafy.upcycle.common.storage.FileReference("PRODUCT_IMAGE",owner("brand")),
                "thumb.jpg","image/jpeg",new java.io.ByteArrayInputStream(bytes),bytes.length).storageKey();
            var product=api("product_model",post("/api/v1/product-models"),brand,Map.of("name","Journey Bag","category","BAG",
                "price",129000,"description","synthetic","thumbnailUrl",key)).get("productModelId").asLong();
            var batch=api("open_batch",post("/api/v1/production-batches"),brand,Map.of("batchName","Journey batch",
                "productModelId",product,"producedQuantity",3)).get("productionBatchId").asLong();
            api("production_input",post("/api/v1/production-batches/{id}/inputs",batch),brand,
                Map.of("inputs",List.of(Map.of("materialId",child,"inputQuantity",9000,"productUsedQuantity",9000,
                    "reusableScrapQuantity",0,"wasteQuantity",0))));
            var confirmed=api("confirm_batch",post("/api/v1/production-batches/{id}/confirm",batch),brand,null);
            org.junit.jupiter.api.Assertions.assertEquals("CONFIRMED",confirmed.get("status").asText());
            var onSale=api("start_product_sales",patch("/api/v1/product-models/{id}/status",product),brand,Map.of("action","ON_SALE"));
            org.junit.jupiter.api.Assertions.assertEquals("ON_SALE",onSale.get("status").asText());eq(3,onSale.get("stockQuantity").asLong());
            eq(0,held(child,"brand"));eq(0,held(material,"brand"));
            record(Map.of("repeat",repeat,"parent_material_id",material,
               "job_id",req.get("jobId").asLong(),"product_model_id",product,"batch_id",batch,
               "processed_child_id",child,"processing_input_g",10000,"production_consumed_g",9000,"sale_stock_items",3,"outcome","PASS"));
        }
    }
    private long available(JsonNode rows,long id) {
        for(var row:rows) if(row.path("materialId").asLong()==id) return row.path("available").asLong();
        throw new AssertionError("missing material "+id);
    }
    private long registerMaterial(String token, String name, long kg) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/materials")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(materialBody(name, kg))))
                .andExpect(status().isOk())
                .andReturn();
        return data(result).get("materialId").asLong();
    }

    private long createListing(String token, long materialId, long kg, long pricePerKg) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/listings")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("materialId", materialId, "quantity", kg,
                                "unit", "KG", "pricePerKg", pricePerKg))))
                .andExpect(status().isOk())
                .andReturn();
        return data(result).get("listingId").asLong();
    }

    private long createTrade(String token, long listingId, long kg) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/trades")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(tradeBody(listingId, kg))))
                .andExpect(status().isOk())
                .andReturn();
        return data(result).get("tradeId").asLong();
    }

    /**
     * 결제 준비 → 승인.
     *
     * <p>테스트에는 카카오페이 키가 없어 {@code MockPaymentGateway} 가 붙는다. 그래도 금액
     * 대조·상태 전이·수량 처리는 실연동과 같은 코드를 지난다 — Mock 에서만 통과하는 경로가
     * 생기지 않게 한 설계다.
     */
    private void payFor(String token, long tradeId) throws Exception {
        mockMvc.perform(post("/api/v1/trades/{id}/payment/ready", tradeId)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/trades/{id}/payment/approve", tradeId)
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("pgToken", "journey-pg-token"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAID"));
    }

    /**
     * 발송한다. <b>온체인 주문을 먼저 붙인다.</b>
     *
     * <p>발송의 선행 조건이다 — 컨트랙트의 {@code markShipped(orderId)} 는 그 번호 없이는
     * 부를 수도 없다. 실제 여정에서는 구매자가 결제 직후 주문에 서명해 그 번호가 붙는데,
     * 이 테스트는 지갑이 없으므로 화면이 하는 일을 대신한다.
     */
    private void ship(String token, long tradeId) throws Exception {
        linkChainOrder(tradeId);
        mockMvc.perform(patch("/api/v1/trades/{id}/ship", tradeId)
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("carrier", "CJ대한통운", "trackingNumber", "1234567890"))))
                .andExpect(status().isOk());
    }

    /** 온체인 주문 번호를 붙인다. 구매자가 결제 뒤 서명하면 붙는 값이다. */
    private void linkChainOrder(long tradeId) {
        tradeRepository.findById(tradeId).ifPresent(trade -> {
            if (trade.getChainTradeId() == null) {
                trade.assignChainTradeId(tradeId + 1000L);
                tradeRepository.save(trade);
            }
        });
    }

    // ── 거들기 ──────────────────────────────────────────────

    private Map<String, Object> materialBody(String name, long kg) {
        return Map.of("materialType", "DENIM", "rootOrigin", "WASTE", "name", name,
                "grade", "A", "quantity", kg, "unit", "KG");
    }

    private Map<String, Object> tradeBody(long listingId, long kg) {
        return Map.of("listingId", listingId, "quantity", kg, "unit", "KG",
                "paymentMethod", "KAKAO_PAY", "receiverName", "받는이",
                "receiverPhone", "010-1111-2222", "zipCode", "12345", "address", "부산시 강서구");
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("data");
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    /**
     * 사업자 가입 → 로그인 → 지갑 연결. 화면의 순서 그대로다.
     *
     * <p><b>가입 응답에 토큰이 없다.</b> 가입과 로그인이 나뉘어 있어 화면도 두 번 부른다.
     * 그래서 여기서도 로그인을 따로 한다 — 붙여 두면 그 계약이 바뀌어도 드러나지 않는다.
     */
    private String signUpBusinessAndLogin(String email, UserRole role, String walletAddress)
            throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup/business")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(businessSignupBody(email, role))))
                .andExpect(status().isOk());

        String token = login(email);
        // 지갑이 있어야 소재를 소유할 수 있다. 없으면 등록이 MATERIAL_WALLET_NOT_LINKED 로 막힌다.
        Long userId = userRepository.findByEmail(email).orElseThrow().getId();
        walletRepository.save(UserWallet.link(userId, walletAddress, SSAFY_CHAIN_ID));
        return token;
    }

    /** 소비자 가입 → 로그인. <b>지갑을 붙이지 않는다</b> — canOwnWallet 이 사업자 3역할뿐이다. */
    private String login(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return "Bearer " + data(result).get("accessToken").asText();
    }

    private Map<String, Object> businessSignupBody(String email, UserRole role) {
        return Map.ofEntries(
                Map.entry("role", role.name()),
                Map.entry("companyName", "저니컴퍼니"),
                Map.entry("businessNumber", "123-45-" + Math.abs(email.hashCode() % 100000)),
                Map.entry("representativeName", "대표자"),
                Map.entry("companyPhone", "051-000-0000"),
                Map.entry("zipCode", "12345"),
                Map.entry("address", "부산시 강서구"),
                Map.entry("addressDetail", "1층"),
                Map.entry("email", email),
                Map.entry("password", PASSWORD));
    }


}
