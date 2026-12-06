package com.project.payment_service;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.project.payment_service.dto.request.PaymentCreateRequest;
import com.project.payment_service.dto.response.PaymentResponse;
import com.project.payment_service.entity.enums.PaymentStatus;
import com.project.payment_service.repository.PaymentRepository;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class PaymentIntegrationTest {

    private static final String FROM = "2020-01-01T00:00:00Z";
    private static final String TO = "2100-01-01T00:00:00Z";

    @Value("${app.kafka.topics.payment-events}")
    private String paymentEventsTopic;

    @Container
    static MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7"));

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.0"));

    static WireMockServer wireMockServer = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    @BeforeAll
    static void startWireMock() {
        wireMockServer.start();
    }

    @AfterAll
    static void stopWireMock() {
        wireMockServer.stop();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mongodb.uri", () -> mongo.getReplicaSetUrl("payment_db"));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("app.external-api.random-url", wireMockServer::baseUrl);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentRepository paymentRepository;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        paymentRepository.deleteAll();
        wireMockServer.resetAll();
    }

    private RequestPostProcessor userToken(UUID id) {
        return jwt().jwt(j -> j.subject(id.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_user"));
    }

    private RequestPostProcessor adminToken(UUID id) {
        return jwt().jwt(j -> j.subject(id.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_admin"));
    }

    private RequestPostProcessor adminToken() {
        return adminToken(UUID.randomUUID());
    }

    private void stubRandomNumber(String body) {
        wireMockServer.stubFor(WireMock.get(urlPathEqualTo("/integers/"))
                .willReturn(aResponse().withHeader("Content-Type", "text/plain").withBody(body)));
    }

    private String json(UUID orderId, String amount) throws Exception {
        return objectMapper.writeValueAsString(
                new PaymentCreateRequest(orderId, new BigDecimal(amount)));
    }

    private UUID createPayment(UUID userId, UUID orderId, String amount, String randomNumber,
                               PaymentStatus expectedStatus) throws Exception {
        stubRandomNumber(randomNumber);

        String body = mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(orderId, amount)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();

        UUID paymentId = objectMapper.readValue(body, PaymentResponse.class).id();
        awaitStatus(paymentId, expectedStatus);
        return paymentId;
    }

    private void awaitStatus(UUID paymentId, PaymentStatus expected) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(paymentRepository.findById(paymentId).orElseThrow().getStatus())
                        .isEqualTo(expected));
    }

    @Test
    @DisplayName("Even number: 202, userId from token, then SUCCESS in MongoDB and CREATE_PAYMENT event in Kafka")
    void createPayment_even_success() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        stubRandomNumber("42");

        String body = mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(orderId, "25.00")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.paymentAmount").value(25.0))
                .andReturn().getResponse().getContentAsString();

        UUID paymentId = objectMapper.readValue(body, PaymentResponse.class).id();
        awaitStatus(paymentId, PaymentStatus.SUCCESS);

        wireMockServer.verify(1, getRequestedFor(urlPathEqualTo("/integers/")));
        assertThat(readMessage(orderId.toString())).contains("SUCCESS");
    }

    @Test
    @DisplayName("Odd number: final status FAILED")
    void createPayment_odd_failed() throws Exception {
        createPayment(UUID.randomUUID(), UUID.randomUUID(), "10.00", "7", PaymentStatus.FAILED);
    }

    @Test
    @DisplayName("External API returned 500: fallback, final status FAILED")
    void createPayment_externalApiDown_failed() throws Exception {
        UUID userId = UUID.randomUUID();
        wireMockServer.stubFor(WireMock.get(urlPathEqualTo("/integers/"))
                .willReturn(aResponse().withStatus(500)));

        String body = mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(UUID.randomUUID(), "10.00")))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();

        awaitStatus(objectMapper.readValue(body, PaymentResponse.class).id(), PaymentStatus.FAILED);
    }

    @Test
    @DisplayName("Foreign userId in request body is ignored: payment is assigned to the token owner")
    void createPayment_userIdInBodyIgnored() throws Exception {
        UUID me = UUID.randomUUID();
        UUID someoneElse = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        stubRandomNumber("42");

        String bodyWithForeignUserId = """
                {"orderId":"%s","userId":"%s","paymentAmount":25.00}
                """.formatted(orderId, someoneElse);

        mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(me))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithForeignUserId))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.userId").value(me.toString()));

        assertThat(paymentRepository.findAll())
                .singleElement()
                .satisfies(p -> assertThat(p.getUserId()).isEqualTo(me));
    }

    @Test
    @DisplayName("Admin also creates a payment for himself (userId from his token)")
    void createPayment_admin_userIdFromToken() throws Exception {
        UUID adminId = UUID.randomUUID();
        stubRandomNumber("42");

        mockMvc.perform(post("/api/v1/payments")
                        .with(adminToken(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(UUID.randomUUID(), "10.00")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.userId").value(adminId.toString()));
    }

    @Test
    @DisplayName("Negative amount: 400, payment is not saved")
    void createPayment_negativeAmount_badRequest() throws Exception {
        mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(UUID.randomUUID(), "-5.00")))
                .andExpect(status().isBadRequest());

        assertThat(paymentRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("Without orderId: 400")
    void createPayment_missingOrderId_badRequest() throws Exception {
        mockMvc.perform(post("/api/v1/payments")
                        .with(userToken(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentAmount\":10.00}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Without token: 401")
    void createPayment_noToken_unauthorized() throws Exception {
        mockMvc.perform(post("/api/v1/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(UUID.randomUUID(), "10.00")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Search by orderId returns the payment")
    void searchPayments_byOrderId() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        createPayment(userId, orderId, "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(userId, UUID.randomUUID(), "30.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments")
                        .param("orderId", orderId.toString())
                        .with(userToken(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].orderId").value(orderId.toString()));
    }

    @Test
    @DisplayName("Search by status returns only payments with this status")
    void searchPayments_byStatus() throws Exception {
        UUID userId = UUID.randomUUID();
        createPayment(userId, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(userId, UUID.randomUUID(), "30.00", "7", PaymentStatus.FAILED);

        mockMvc.perform(get("/api/v1/payments")
                        .param("status", "FAILED")
                        .with(userToken(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].status").value("FAILED"));
    }

    @Test
    @DisplayName("USER without userId sees only own payments")
    void searchPayments_userWithoutUserId_seesOnlyOwn() throws Exception {
        UUID me = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        createPayment(me, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(other, UUID.randomUUID(), "40.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments").with(userToken(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].userId").value(me.toString()));
    }

    @Test
    @DisplayName("USER passes foreign userId: filter is replaced by token, only own payments are visible")
    void searchPayments_userForeignUserId_overridden() throws Exception {
        UUID me = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        createPayment(me, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(other, UUID.randomUUID(), "40.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments")
                        .param("userId", other.toString())
                        .with(userToken(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].userId").value(me.toString()));
    }

    @Test
    @DisplayName("Own token and foreign orderId: empty result, foreign payments are not visible")
    void searchPayments_foreignOrder_empty() throws Exception {
        UUID attacker = UUID.randomUUID();
        UUID victimOrder = UUID.randomUUID();
        createPayment(UUID.randomUUID(), victimOrder, "25.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments")
                        .param("orderId", victimOrder.toString())
                        .with(userToken(attacker)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    @DisplayName("ADMIN with userId sees this user's payments, without userId sees all")
    void searchPayments_admin() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        createPayment(first, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(second, UUID.randomUUID(), "40.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments")
                        .param("userId", second.toString())
                        .with(adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].userId").value(second.toString()));

        mockMvc.perform(get("/api/v1/payments").with(adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    @DisplayName("Search without token: 401")
    void searchPayments_noToken_unauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/payments"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("User summary for period counts only SUCCESS payments")
    void userSummary_countsOnlySuccessful() throws Exception {
        UUID userId = UUID.randomUUID();
        createPayment(userId, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(userId, UUID.randomUUID(), "100.00", "7", PaymentStatus.FAILED);

        mockMvc.perform(get("/api/v1/payments/users/{userId}/summary", userId)
                        .param("from", FROM).param("to", TO)
                        .with(userToken(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(25.0));
    }

    @Test
    @DisplayName("Summary without payments for period is zero")
    void userSummary_noPayments_zero() throws Exception {
        UUID userId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/payments/users/{userId}/summary", userId)
                        .param("from", FROM).param("to", TO)
                        .with(userToken(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    @DisplayName("Foreign user summary is forbidden (403), admin is allowed")
    void userSummary_foreignUser_forbidden_adminAllowed() throws Exception {
        UUID owner = UUID.randomUUID();
        createPayment(owner, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payments/users/{userId}/summary", owner)
                        .param("from", FROM).param("to", TO)
                        .with(userToken(UUID.randomUUID())))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/payments/users/{userId}/summary", owner)
                        .param("from", FROM).param("to", TO)
                        .with(adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(25.0));
    }

    @Test
    @DisplayName("Total summary for all users: admin only, only SUCCESS payments are counted")
    void totalSummary_onlyAdmin() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        createPayment(first, UUID.randomUUID(), "25.00", "42", PaymentStatus.SUCCESS);
        createPayment(second, UUID.randomUUID(), "40.00", "42", PaymentStatus.SUCCESS);
        createPayment(second, UUID.randomUUID(), "100.00", "7", PaymentStatus.FAILED);

        mockMvc.perform(get("/api/v1/payments/summary")
                        .param("from", FROM).param("to", TO)
                        .with(userToken(first)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/payments/summary")
                        .param("from", FROM).param("to", TO)
                        .with(adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(65.0));
    }

    private String readMessage(String mustContain) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(paymentEventsTopic));
            String[] holder = new String[1];
            await().atMost(Duration.ofSeconds(15)).until(() -> {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (r.value().contains(mustContain)) {
                        holder[0] = r.value();
                        return true;
                    }
                }
                return false;
            });
            return holder[0];
        }
    }
}