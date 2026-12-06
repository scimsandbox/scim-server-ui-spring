package de.palsoftware.scim.server.ui.repository;

import de.palsoftware.scim.server.ui.PostgresIntegrationTestSupport;
import de.palsoftware.scim.server.ui.TestClientRegistrationConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executes {@link WorkspaceStatsRepository}'s native PostgreSQL stats query against a dedicated
 * schema whose {@code scim_users} multi-valued columns use {@code JSON} (matching
 * {@code scim-server-db/sql/V1__init_common_schema.sql}) rather than Hibernate 7's
 * {@code ddl-auto=create-drop} {@code jsonb} columns, without mutating the shared {@code public}
 * schema used by other integration tests.
 */
@Import(TestClientRegistrationConfig.class)
@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = {
        "spring.jpa.open-in-view=false",
        "AUTH0_CLIENT_ID=test-client",
        "AUTH0_CLIENT_SECRET=test-secret",
        "AUTH0_REDIRECT_URI=https://ui.scimsandbox.net/login/oauth2/code/auth0",
        "AUTH0_ISSUER_URI=https://test.auth0.com/",
        "APP_WEBSITE_URL=https://website.example.test"
})
class WorkspaceStatsRepositoryIntegrationTest extends PostgresIntegrationTestSupport {

    private static final String STATS_SCHEMA = "workspace_stats_test";

    @Autowired
    private WorkspaceStatsRepository workspaceStatsRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CacheManager cacheManager;

    @BeforeAll
    void createProductionAlignedStatsSchema() {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + STATS_SCHEMA + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + STATS_SCHEMA);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.workspaces (
                    id UUID PRIMARY KEY,
                    name VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.scim_users (
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL REFERENCES workspace_stats_test.workspaces (id) ON DELETE CASCADE,
                    user_name VARCHAR(255) NOT NULL,
                    active BOOLEAN NOT NULL,
                    emails JSON,
                    phone_numbers JSON,
                    addresses JSON,
                    entitlements JSON,
                    roles JSON,
                    ims JSON,
                    photos JSON,
                    x509_certificates JSON,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    last_modified TIMESTAMP WITH TIME ZONE NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.scim_groups (
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL REFERENCES workspace_stats_test.workspaces (id) ON DELETE CASCADE,
                    display_name VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    last_modified TIMESTAMP WITH TIME ZONE NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.scim_group_memberships (
                    id UUID PRIMARY KEY,
                    group_id UUID NOT NULL REFERENCES workspace_stats_test.scim_groups (id) ON DELETE CASCADE,
                    workspace_id UUID NOT NULL,
                    member_value UUID NOT NULL,
                    member_type VARCHAR(255) NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.workspace_tokens (
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL REFERENCES workspace_stats_test.workspaces (id) ON DELETE CASCADE,
                    token_hash VARCHAR(255) NOT NULL UNIQUE,
                    name VARCHAR(255) NOT NULL,
                    revoked BOOLEAN NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE workspace_stats_test.scim_request_logs (
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL REFERENCES workspace_stats_test.workspaces (id) ON DELETE CASCADE,
                    http_method VARCHAR(255) NOT NULL,
                    request_path TEXT NOT NULL,
                    http_status INTEGER,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL
                )
                """);
    }

    @AfterAll
    void dropStatsSchema() {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + STATS_SCHEMA + " CASCADE");
    }

    @BeforeEach
    void clearStatsCache() {
        Cache cache = cacheManager.getCache("workspaceStats");
        if (cache != null) {
            cache.clear();
        }
    }

    @Test
    @Transactional
    void fetchWorkspaceDataStats_emptyTables_returnsAllZeroes() {
        useStatsSchema();

        WorkspaceDataStats stats = workspaceStatsRepository.fetchWorkspaceDataStats(UUID.randomUUID());

        assertThat(stats).isEqualTo(new WorkspaceDataStats(
                0L, 0L, 0L, 0L,
                0L, 0L, 0L, 0L,
                0L, 0L, 0L, 0L,
                0L, 0L));
        assertThat(stats.userAttributeObjectCount()).isZero();
        assertThat(stats.objectCount()).isZero();
        assertThat(stats.relationCount()).isZero();
        assertThat(stats.storedRowCount()).isZero();
    }

    @Test
    @Transactional
    void fetchWorkspaceDataStats_populatedWorkspace_countsJsonArraysAndIsolatesOtherWorkspaces() {
        useStatsSchema();

        UUID targetWorkspaceId = UUID.randomUUID();
        UUID otherWorkspaceId = UUID.randomUUID();
        UUID emptyWorkspaceId = UUID.randomUUID();
        insertWorkspace(targetWorkspaceId, "target-ws");
        insertWorkspace(otherWorkspaceId, "other-ws");
        insertWorkspace(emptyWorkspaceId, "empty-ws");

        UUID targetUser1 = UUID.randomUUID();
        UUID targetUser2 = UUID.randomUUID();
        insertUser(targetUser1, targetWorkspaceId, "user1",
                jsonArray(2), jsonArray(4), jsonArray(5), jsonArray(6),
                jsonArray(7), jsonArray(8), jsonArray(9), jsonArray(10));
        insertUser(targetUser2, targetWorkspaceId, "user2",
                jsonArray(1), null, "[]", null,
                "[]", null, "[]", null);

        UUID otherUser = UUID.randomUUID();
        insertUser(otherUser, otherWorkspaceId, "other-user",
                jsonArray(3), jsonArray(3), jsonArray(3), jsonArray(3),
                jsonArray(3), jsonArray(3), jsonArray(3), jsonArray(3));

        UUID group1 = UUID.randomUUID();
        UUID group2 = UUID.randomUUID();
        UUID group3 = UUID.randomUUID();
        insertGroup(group1, targetWorkspaceId, "group-1");
        insertGroup(group2, targetWorkspaceId, "group-2");
        insertGroup(group3, targetWorkspaceId, "group-3");

        UUID otherGroup = UUID.randomUUID();
        insertGroup(otherGroup, otherWorkspaceId, "other-group");

        insertMembership(group1, targetWorkspaceId, targetUser1);
        insertMembership(group1, targetWorkspaceId, targetUser2);
        insertMembership(group2, targetWorkspaceId, targetUser1);
        insertMembership(group2, targetWorkspaceId, targetUser2);
        insertMembership(group3, targetWorkspaceId, targetUser1);
        insertMembership(group3, targetWorkspaceId, targetUser2);
        insertMembership(otherGroup, otherWorkspaceId, otherUser);

        for (int i = 0; i < 4; i++) {
            insertToken(targetWorkspaceId, "target-token-" + i);
        }
        insertToken(otherWorkspaceId, "other-token-0");

        for (int i = 0; i < 5; i++) {
            insertLog(targetWorkspaceId, "/scim/v2/Users/" + i);
        }
        insertLog(otherWorkspaceId, "/scim/v2/Users/other");

        WorkspaceDataStats targetStats = workspaceStatsRepository.fetchWorkspaceDataStats(targetWorkspaceId);

        assertThat(targetStats.userCount()).isEqualTo(2L);
        assertThat(targetStats.groupCount()).isEqualTo(3L);
        assertThat(targetStats.tokenCount()).isEqualTo(4L);
        assertThat(targetStats.logCount()).isEqualTo(5L);
        assertThat(targetStats.emailCount()).isEqualTo(3L);
        assertThat(targetStats.phoneNumberCount()).isEqualTo(4L);
        assertThat(targetStats.addressCount()).isEqualTo(5L);
        assertThat(targetStats.entitlementCount()).isEqualTo(6L);
        assertThat(targetStats.roleCount()).isEqualTo(7L);
        assertThat(targetStats.imCount()).isEqualTo(8L);
        assertThat(targetStats.photoCount()).isEqualTo(9L);
        assertThat(targetStats.x509CertificateCount()).isEqualTo(10L);
        assertThat(targetStats.groupMembershipCount()).isEqualTo(6L);
        assertThat(targetStats.estimatedRowBytes()).isPositive();
        assertThat(targetStats.userAttributeObjectCount()).isEqualTo(52L);
        assertThat(targetStats.objectCount()).isEqualTo(66L);
        assertThat(targetStats.relationCount()).isEqualTo(6L);
        assertThat(targetStats.storedRowCount()).isEqualTo(72L);

        WorkspaceDataStats emptyStats = workspaceStatsRepository.fetchWorkspaceDataStats(emptyWorkspaceId);

        assertThat(emptyStats).isEqualTo(new WorkspaceDataStats(
                0L, 0L, 0L, 0L,
                0L, 0L, 0L, 0L,
                0L, 0L, 0L, 0L,
                0L, 0L));
    }

    private void useStatsSchema() {
        entityManager.createNativeQuery("SET LOCAL search_path TO " + STATS_SCHEMA).executeUpdate();
    }

    private void insertWorkspace(UUID id, String name) {
        entityManager.createNativeQuery("""
                INSERT INTO workspaces (id, name, created_at, updated_at)
                VALUES (:id, :name, NOW(), NOW())
                """)
                .setParameter("id", id)
                .setParameter("name", name)
                .executeUpdate();
    }

    private void insertUser(
            UUID id,
            UUID workspaceId,
            String userName,
            String emails,
            String phoneNumbers,
            String addresses,
            String entitlements,
            String roles,
            String ims,
            String photos,
            String x509Certificates) {
        entityManager.createNativeQuery("""
                INSERT INTO scim_users (
                    id, workspace_id, user_name, active,
                    emails, phone_numbers, addresses, entitlements,
                    roles, ims, photos, x509_certificates,
                    created_at, last_modified
                )
                VALUES (
                    :id, :workspaceId, :userName, TRUE,
                    CAST(:emails AS json), CAST(:phoneNumbers AS json),
                    CAST(:addresses AS json), CAST(:entitlements AS json),
                    CAST(:roles AS json), CAST(:ims AS json),
                    CAST(:photos AS json), CAST(:x509Certificates AS json),
                    NOW(), NOW()
                )
                """)
                .setParameter("id", id)
                .setParameter("workspaceId", workspaceId)
                .setParameter("userName", userName)
                .setParameter("emails", emails)
                .setParameter("phoneNumbers", phoneNumbers)
                .setParameter("addresses", addresses)
                .setParameter("entitlements", entitlements)
                .setParameter("roles", roles)
                .setParameter("ims", ims)
                .setParameter("photos", photos)
                .setParameter("x509Certificates", x509Certificates)
                .executeUpdate();
    }

    private void insertGroup(UUID id, UUID workspaceId, String displayName) {
        entityManager.createNativeQuery("""
                INSERT INTO scim_groups (id, workspace_id, display_name, created_at, last_modified)
                VALUES (:id, :workspaceId, :displayName, NOW(), NOW())
                """)
                .setParameter("id", id)
                .setParameter("workspaceId", workspaceId)
                .setParameter("displayName", displayName)
                .executeUpdate();
    }

    private void insertMembership(UUID groupId, UUID workspaceId, UUID memberValue) {
        entityManager.createNativeQuery("""
                INSERT INTO scim_group_memberships (id, group_id, workspace_id, member_value, member_type)
                VALUES (:id, :groupId, :workspaceId, :memberValue, 'User')
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("groupId", groupId)
                .setParameter("workspaceId", workspaceId)
                .setParameter("memberValue", memberValue)
                .executeUpdate();
    }

    private void insertToken(UUID workspaceId, String name) {
        entityManager.createNativeQuery("""
                INSERT INTO workspace_tokens (id, workspace_id, token_hash, name, revoked, created_at, updated_at)
                VALUES (:id, :workspaceId, :tokenHash, :name, FALSE, NOW(), NOW())
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("workspaceId", workspaceId)
                .setParameter("tokenHash", UUID.randomUUID().toString().replace("-", "") + "0".repeat(32))
                .setParameter("name", name)
                .executeUpdate();
    }

    private void insertLog(UUID workspaceId, String requestPath) {
        entityManager.createNativeQuery("""
                INSERT INTO scim_request_logs (id, workspace_id, http_method, request_path, http_status, created_at)
                VALUES (:id, :workspaceId, 'GET', :requestPath, 200, NOW())
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("workspaceId", workspaceId)
                .setParameter("requestPath", requestPath)
                .executeUpdate();
    }

    private static String jsonArray(int count) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"value\":\"v").append(i).append("\"}");
        }
        return sb.append(']').toString();
    }
}
