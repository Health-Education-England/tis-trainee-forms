package uk.nhs.hee.tis.trainee.forms.migration;

import static io.flamingock.internal.common.core.response.data.ChangeStatus.ALREADY_APPLIED;
import static io.flamingock.support.domain.AuditEntryDefinition.APPLIED;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsInRelativeOrder;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.S3;

import io.awspring.cloud.sns.core.SnsTemplate;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import io.flamingock.internal.common.core.error.FlamingockException;
import io.flamingock.internal.common.core.response.data.ChangeResult;
import io.flamingock.internal.common.core.response.data.ChangeStatus;
import io.flamingock.internal.common.core.response.data.ExecuteResponseData;
import io.flamingock.internal.common.core.response.data.StageResult;
import io.flamingock.internal.core.builder.AbstractChangeRunnerBuilder;
import io.flamingock.springboot.testsupport.FlamingockSpringBootTest;
import io.flamingock.springboot.testsupport.FlamingockSpringBootTestSupport;
import java.io.IOException;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.nhs.hee.tis.trainee.forms.DockerImageNames;

/**
 * Tests that Flamingock runs Mongock change units and Flamingock changes as expected.
 */
@FlamingockSpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "flamingock.enabled=true")
@Testcontainers
class DatabaseMigrationIntegrationTest {

  private static final String S3_BUCKET = UUID.randomUUID().toString();

  @Container
  @ServiceConnection
  private static final MongoDBContainer mongoContainer = new MongoDBContainer(
      DockerImageNames.MONGO);

  @Container
  private static final LocalStackContainer localstack = new LocalStackContainer(
      DockerImageNames.LOCALSTACK)
      .withServices(S3);

  @DynamicPropertySource
  private static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.cloud.aws.region.static", localstack::getRegion);
    registry.add("spring.cloud.aws.credentials.access-key", localstack::getAccessKey);
    registry.add("spring.cloud.aws.credentials.secret-key", localstack::getSecretKey);

    registry.add("application.file-store.bucket", () -> S3_BUCKET);
    registry.add("spring.cloud.aws.s3.endpoint",
        () -> localstack.getEndpointOverride(S3).toString());
    registry.add("spring.cloud.aws.s3.path-style-access-enabled", () -> true);
  }

  @Autowired
  private FlamingockSpringBootTestSupport testSupport;

  @Autowired
  private AbstractChangeRunnerBuilder<?, ?> builderFromContext;

  @Autowired
  private MongoTemplate mongoTemplate;

  @MockitoBean
  private SnsTemplate snsTemplate;

  @MockitoBean
  private SqsTemplate sqsTemplate;

  private AtomicReference<ExecuteResponseData> result;

  @BeforeEach
  void setUp() throws IOException, InterruptedException {
    mongoTemplate.getDb().drop();

    result = new AtomicReference<>();
    builderFromContext.setPipelineCompletedListener(event -> result.set(event.getResult()));

    // Create S3 bucket.
    String[] createBucketCmd = {
        "awslocal", "s3api", "create-bucket",
        "--bucket", S3_BUCKET,
        "--region", localstack.getRegion()
    };
    var bucketResult = localstack.execInContainer(createBucketCmd);
    assertThat("S3 bucket creation failed.", bucketResult.getExitCode(), is(0));
  }

  @Test
  void shouldErrorOnMissingMigrationHistory() {
    testSupport
        .givenBuilderFromContext()
        .whenRun()
        .thenExpectException(FlamingockException.class, null)
        .verify();

    ExecuteResponseData responseData = result.get();
    assertThat("Unexpected result", responseData, nullValue());
  }

  @Test
  void shouldApplyOutstandingLegacyMigrations() {
    Document legacyEntry = new Document("executionId", "legacy-execution")
        .append("changeId", "deletePilotForms")
        .append("author", "tis-trainee-team")
        .append("timestamp", new Date())
        .append("state", "EXECUTED")
        .append("type", "EXECUTION")
        .append("changeLogClass", DeletePilotForms.class.getName())
        .append("changeSetMethod", "migrate")
        .append("executionMillis", 1L)
        .append("executionHostname", "localhost")
        .append("systemChange", false);
    mongoTemplate.getCollection("mongockChangeLog").insertOne(legacyEntry);

    testSupport
        .givenBuilderFromContext()
        .whenRun()
        .thenExpectAuditFinalStateSequence(
            APPLIED("deletePilotForms"),
            APPLIED("recalculateTotalLeave"),
            APPLIED("deleteTestForm"),
            APPLIED("sortWorkPlacements"),
            APPLIED("convertObjectIdsToUuidStrings"),
            APPLIED("ConvertUuidStringsToUuidObjects"),
            APPLIED("AddPartialDeleteMetadataToS3"),
            APPLIED("fixLtftSubmissionDates"),
            APPLIED("convertFormrToAudited"),
            APPLIED("convertFormrToAudited2"),
            APPLIED("fixDuplicateFormrRefs"),
            APPLIED("populateLtftResponsibleRole"),
            APPLIED("withdrawLegacyLtft"),
            APPLIED("migrateLtftStartDates")
        )
        .verify();

    ExecuteResponseData responseData = result.get();
    assertThat("Unexpected result", responseData, notNullValue());

    assertThat("Unexpected total stage count.", responseData.getTotalStages(), is(2));
    assertThat("Unexpected total change count.", responseData.getTotalChanges(), is(15));

    StageResult systemStage = getStageResult(responseData, "flamingock-system-stage");
    ChangeResult systemChange = systemStage.getChanges().get(0);
    assertThat("Unexpected change ID.", systemChange.getChangeId(),
        is("migration-mongock-to-flamingock-community"));
    assertThat("Unexpected change status", systemChange.getStatus(), is(ChangeStatus.APPLIED));

    StageResult legacyStage = getStageResult(responseData, "flamingock-legacy-stage");
    List<ChangeResult> legacyChanges = legacyStage.getChanges();

    assertThat("Unexpected changes.", legacyChanges, containsInRelativeOrder(
        allOf(
            hasProperty("changeId", is("deletePilotForms")),
            hasProperty("status", is(ALREADY_APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("recalculateTotalLeave")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("deleteTestForm")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("sortWorkPlacements")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("convertObjectIdsToUuidStrings")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("ConvertUuidStringsToUuidObjects")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("AddPartialDeleteMetadataToS3")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("fixLtftSubmissionDates")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("convertFormrToAudited")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("convertFormrToAudited2")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("fixDuplicateFormrRefs")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("populateLtftResponsibleRole")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("withdrawLegacyLtft")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        ),
        allOf(
            hasProperty("changeId", is("migrateLtftStartDates")),
            hasProperty("status", is(ChangeStatus.APPLIED))
        )
    ));
  }

  /**
   * Get the stage result for the given stage ID from the response data.
   *
   * @param responseData The response data containing the stage results.
   * @param stageId      The ID of the stage to retrieve.
   * @return The stage result for the given stage ID.
   * @throws IllegalStateException if no stage result is found for the given stage ID.
   */
  private StageResult getStageResult(ExecuteResponseData responseData, String stageId) {
    return responseData.getStages().stream()
        .filter(stageResult -> stageResult.getStageId().equals(stageId))
        .findFirst()
        .orElseThrow(
            () -> new IllegalStateException("No stage result found for stage ID: " + stageId));

  }
}
