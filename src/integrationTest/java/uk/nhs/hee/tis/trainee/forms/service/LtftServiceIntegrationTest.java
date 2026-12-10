/*
 * The MIT License (MIT)
 *
 * Copyright 2025 Crown Copyright (Health Education England)
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
 * associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
 * NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

package uk.nhs.hee.tis.trainee.forms.service;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.fge.jsonpatch.JsonPatch;
import io.awspring.cloud.sns.core.SnsTemplate;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.nhs.hee.tis.trainee.forms.DockerImageNames;
import uk.nhs.hee.tis.trainee.forms.dto.FeaturesDto;
import uk.nhs.hee.tis.trainee.forms.dto.FeaturesDto.FormFeatures;
import uk.nhs.hee.tis.trainee.forms.dto.FeaturesDto.FormFeatures.LtftFeatures;
import uk.nhs.hee.tis.trainee.forms.dto.FormPatchDto;
import uk.nhs.hee.tis.trainee.forms.dto.LtftAdminSummaryDto;
import uk.nhs.hee.tis.trainee.forms.dto.LtftFormDto;
import uk.nhs.hee.tis.trainee.forms.dto.LtftFormDto.StatusDto.LftfStatusInfoDetailDto;
import uk.nhs.hee.tis.trainee.forms.dto.LtftFormDto.StatusDto.StatusInfoDto;
import uk.nhs.hee.tis.trainee.forms.dto.PersonDto;
import uk.nhs.hee.tis.trainee.forms.dto.enumeration.LifecycleState;
import uk.nhs.hee.tis.trainee.forms.dto.identity.AdminIdentity;
import uk.nhs.hee.tis.trainee.forms.dto.identity.TraineeIdentity;
import uk.nhs.hee.tis.trainee.forms.model.AbstractAuditedForm.Status;
import uk.nhs.hee.tis.trainee.forms.model.AbstractAuditedForm.Status.StatusInfo;
import uk.nhs.hee.tis.trainee.forms.model.LtftForm;
import uk.nhs.hee.tis.trainee.forms.model.LtftSubmissionHistory;
import uk.nhs.hee.tis.trainee.forms.model.ReviewStageStatus;
import uk.nhs.hee.tis.trainee.forms.model.content.CctChange;
import uk.nhs.hee.tis.trainee.forms.model.content.LtftContent;
import uk.nhs.hee.tis.trainee.forms.model.content.LtftContent.ProgrammeMembership;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class LtftServiceIntegrationTest {

  private static final String DBC = "TEST-DBC";
  private static final String ADMIN_NAME = "Ad Min";
  private static final String ADMIN_EMAIL = "ad.min@test.com";
  private static final ReviewStageStatus LEGACY_STAGE = new ReviewStageStatus(1, "Legacy Stage");

  private static final String TRAINEE_ID = "47165";
  private static final UUID PM_UUID = UUID.randomUUID();

  @Container
  @ServiceConnection
  private static final MongoDBContainer mongoContainer = new MongoDBContainer(
      DockerImageNames.MONGO);

  @Autowired
  private LtftService service;

  @Autowired
  private AdminIdentity adminIdentity;

  @Autowired
  private TraineeIdentity traineeIdentity;

  @Autowired
  private MongoTemplate template;

  @MockitoBean
  private SnsTemplate snsTemplate;

  @MockitoBean
  private JwtDecoder jwtDecoder;

  @BeforeEach
  void setUp() {
    traineeIdentity.setTraineeId(TRAINEE_ID);
    traineeIdentity.setFeatures(FeaturesDto.builder()
        .forms(FormFeatures.builder()
            .ltft(LtftFeatures.builder()
                .enabled(true)
                .qualifyingProgrammes(Set.of(PM_UUID.toString()))
                .build())
            .build())
        .build());
  }

  @AfterEach
  void tearDown() {
    template.findAllAndRemove(new Query(), LtftForm.class);
    template.findAllAndRemove(new Query(), LtftSubmissionHistory.class);
  }

  @Test
  void shouldNotGenerateFormRefForDrafts() {
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("my test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    LtftFormDto saved = service.createLtftForm(dto).orElseThrow();
    assertThat("Unexpected form ref.", saved.formRef(), nullValue());
  }

  @Test
  void shouldNotCountDraftsWhenGeneratingFormRefSuffix() {
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("my test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    LtftFormDto draft1 = service.createLtftForm(dto).orElseThrow();
    LtftFormDto draft2 = service.createLtftForm(dto).orElseThrow();
    assertThat("Unexpected form ID.", draft1.id(), not(draft2.id()));

    LtftFormDto submitted1 = service.submitLtftForm(draft1.id(), null).orElseThrow();
    assertThat("Unexpected form ID.", submitted1.id(), is(draft1.id()));
    assertThat("Unexpected form ref.", submitted1.formRef(), is("ltft_" + TRAINEE_ID + "_001"));
  }

  @Test
  void shouldCountSubmittedWhenGeneratingFormRefSuffix() {
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("my test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    LtftFormDto draft1 = service.createLtftForm(dto).orElseThrow();
    LtftFormDto draft2 = service.createLtftForm(dto).orElseThrow();
    assertThat("Unexpected form ID.", draft1.id(), not(draft2.id()));

    LtftFormDto submitted1 = service.submitLtftForm(draft1.id(), null).orElseThrow();
    assertThat("Unexpected form ID.", submitted1.id(), is(draft1.id()));
    assertThat("Unexpected form ref.", submitted1.formRef(), is("ltft_" + TRAINEE_ID + "_001"));

    LtftFormDto submitted2 = service.submitLtftForm(draft2.id(), null).orElseThrow();
    assertThat("Unexpected form ID.", submitted2.id(), is(draft2.id()));
    assertThat("Unexpected form ref.", submitted2.formRef(), is("ltft_" + TRAINEE_ID + "_002"));
  }

  @Test
  void shouldIncrementRevisionWhenUnsubmittedNotChangeFormRefAndTakeSnapshotsOnEachSubmission() {
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("my test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    LtftFormDto draft = service.createLtftForm(dto).orElseThrow();

    LtftFormDto submitted = service.submitLtftForm(draft.id(), null).orElseThrow();
    assertThat("Unexpected form ID.", submitted.id(), is(draft.id()));
    assertThat("Unexpected form ref.", submitted.formRef(), is("ltft_" + TRAINEE_ID + "_001"));

    LtftFormDto.StatusDto.LftfStatusInfoDetailDto reason
        = new LtftFormDto.StatusDto.LftfStatusInfoDetailDto("reason", "message");
    LtftFormDto unsubmitted = service.unsubmitLtftForm(submitted.id(), reason).orElseThrow();
    assertThat("Unexpected form ID.", unsubmitted.id(), is(submitted.id()));
    assertThat("Unexpected form ref.", unsubmitted.formRef(), is(submitted.formRef()));

    LtftFormDto resubmitted = service.submitLtftForm(draft.id(), null).orElseThrow();
    assertThat("Unexpected form ID.", resubmitted.id(), is(draft.id()));
    assertThat("Unexpected form ref.", resubmitted.formRef(), is("ltft_" + TRAINEE_ID + "_001"));

    Query query = new Query().with(Sort.by(Sort.Direction.ASC, "revision"));
    List<LtftSubmissionHistory> savedSubmissionHistories = template.find(query,
        LtftSubmissionHistory.class);

    assertThat("Unexpected number of submission histories.",
        savedSubmissionHistories.size(), is(2));
    assertThat("Unexpected history revision.", savedSubmissionHistories.get(0).getRevision(),
        is(0));
    assertThat("Unexpected history revision.", savedSubmissionHistories.get(1).getRevision(),
        is(1));
    assertThat("Unexpected history form ref.", savedSubmissionHistories.get(0).getFormRef(),
        is(submitted.formRef()));
    assertThat("Unexpected history form ref.", savedSubmissionHistories.get(1).getFormRef(),
        is(submitted.formRef()));

    List<LtftForm> savedLtftForms = template.findAll(LtftForm.class);
    assertThat("Unexpected number of ltft forms.", savedLtftForms.size(),
        is(1));
    assertThat("Unexpected ltft revision.", savedLtftForms.get(0).getRevision(),
        is(1));
    assertThat("Unexpected ltft form ref.", savedLtftForms.get(0).getFormRef(),
        is(submitted.formRef()));
  }

  @Test
  void shouldReturnConsistentAdminSummariesWhenPagedAndSortedOnNonUniqueField() {
    String dbc = UUID.randomUUID().toString();
    adminIdentity.setGroups(Set.of(dbc));

    for (int i = 0; i < 10; i++) {
      LtftForm ltft = new LtftForm();
      ltft.setId(UUID.randomUUID());
      ltft.setContent(LtftContent.builder()
          .change(CctChange.builder()
              .startDate(LocalDate.now())
              .build())
          .programmeMembership(ProgrammeMembership.builder()
              .designatedBodyCode(dbc)
              .build())
          .build());
      ltft.setLifecycleState(LifecycleState.SUBMITTED);

      template.save(ltft);
    }

    Set<UUID> ids = new HashSet<>();
    Sort sort = Sort.by("daysToStart");

    for (int i = 0; i < 10; i++) {
      PageRequest pageable = PageRequest.of(i, 1, sort);
      Page<LtftAdminSummaryDto> summaries = service.getAdminLtftSummaries(Map.of(), pageable);
      LtftAdminSummaryDto summary = summaries.getContent().get(0);
      ids.add(summary.id());
    }

    assertThat("Unexpected ID count.", ids, hasSize(10));
  }

  @Test
  void shouldMoveLtftFormsAndSubmissionHistoryBetweenTrainees() {
    String fromTraineeId = TRAINEE_ID;
    String toTraineeId = "50";

    // Create and submit a form for the source trainee
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(fromTraineeId)
        .name("test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    LtftFormDto draft = service.createLtftForm(dto).orElseThrow();
    service.submitLtftForm(draft.id(), null).orElseThrow();

    // Create another draft form
    service.createLtftForm(dto).orElseThrow();

    Map<String, Integer> movedStats = service.moveLtftForms(fromTraineeId, toTraineeId);

    List<LtftForm> originalTraineeForms = template.find(
        Query.query(Criteria.where("traineeTisId").is(fromTraineeId)),
        LtftForm.class);
    List<LtftForm> newTraineeForms = template.find(
        Query.query(Criteria.where("traineeTisId").is(toTraineeId)),
        LtftForm.class);

    assertThat("Unexpected forms remaining for original trainee",
        originalTraineeForms, hasSize(0));
    assertThat("Unexpected number of moved forms",
        newTraineeForms, hasSize(2));

    // Check submission history was moved
    List<LtftSubmissionHistory> originalTraineeHistory = template.find(
        Query.query(Criteria.where("traineeTisId").is(fromTraineeId)),
        LtftSubmissionHistory.class);
    List<LtftSubmissionHistory> newTraineeHistory = template.find(
        Query.query(Criteria.where("traineeTisId").is(toTraineeId)),
        LtftSubmissionHistory.class);

    assertThat("Unexpected submission history remaining for original trainee",
        originalTraineeHistory, hasSize(0));
    assertThat("Unexpected number of moved submission history records",
        newTraineeHistory, hasSize(1));
    Map<String, Integer> expectedStats = Map.of("ltft", 2, "ltft-submission", 1);
    assertThat("Unexpected move stats", movedStats, is(expectedStats));
  }

  @Test
  void shouldNotMoveFormsWhenFromTraineeHasNoForms() {
    String toTraineeId = "50";

    Map<String, Integer> movedStats = service.moveLtftForms(TRAINEE_ID, toTraineeId);

    List<LtftForm> newTraineeForms = template.find(
        Query.query(Criteria.where("traineeTisId").is(toTraineeId)),
        LtftForm.class);
    List<LtftSubmissionHistory> newTraineeHistory = template.find(
        Query.query(Criteria.where("traineeTisId").is(toTraineeId)),
        LtftSubmissionHistory.class);

    assertThat("Unexpected forms created for target trainee",
        newTraineeForms, hasSize(0));
    assertThat("Unexpected submission history created for target trainee",
        newTraineeHistory, hasSize(0));
    Map<String, Integer> expectedStats = Map.of("ltft", 0, "ltft-submission", 0);
    assertThat("Unexpected move stats", movedStats, is(expectedStats));
  }

  @Test
  void shouldNotMoveFormsWhenEitherTraineeIdIsNull() {
    String fromTraineeId = TRAINEE_ID;

    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(fromTraineeId)
        .name("test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .build())
        .build();

    service.createLtftForm(dto);

    service.moveLtftForms(fromTraineeId, null);
    service.moveLtftForms(null, "50");
    service.moveLtftForms(null, null);

    List<LtftForm> originalTraineeForms = template.find(
        Query.query(Criteria.where("traineeTisId").is(fromTraineeId)),
        LtftForm.class);

    assertThat("Unexpected forms moved when trainee ID null",
        originalTraineeForms, hasSize(1));
  }

  // -- retired review stages: legacy in-flight forms --

  /**
   * Configure the admin identity for the test DBC.
   */
  private void configureAdmin() {
    adminIdentity.setGroups(Set.of(DBC));
    adminIdentity.setName(ADMIN_NAME);
    adminIdentity.setEmail(ADMIN_EMAIL);
  }

  /**
   * Create an UNDER_REVIEW form via the normal service flow, then inject a legacy review stage into
   * its current status and latest history entry, to simulate a form that entered a review stage
   * before review stages were retired.
   *
   * @return The ID of the form.
   */
  private UUID underReviewFormWithLegacyReviewStage() throws MethodArgumentNotValidException {
    configureAdmin();
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .designatedBodyCode(DBC)
            .build())
        .build();
    LtftFormDto draft = service.createLtftForm(dto).orElseThrow();
    LtftFormDto submitted = service.submitLtftForm(draft.id(), null).orElseThrow();
    LtftFormDto underReview = service.startReview(submitted.id()).orElseThrow();

    LtftForm form = template.findById(underReview.id(), LtftForm.class);
    Status status = form.getStatus();
    StatusInfo staged = status.current().withReviewStage(LEGACY_STAGE);
    List<StatusInfo> history = new ArrayList<>(status.history());
    history.set(history.size() - 1, staged);
    form.setStatus(new Status(staged, status.submitted(), history));
    template.save(form);

    return form.getId();
  }

  /**
   * Assert that the persisted form has moved out of its legacy review stage, while the legacy stage
   * is retained in the status history.
   *
   * @param formId The ID of the form to check.
   */
  private void assertLegacyReviewStageClearedButRetainedInHistory(UUID formId) {
    LtftForm persisted = template.findById(formId, LtftForm.class);
    assertThat("Unexpected persisted current review stage.",
        persisted.getStatus().current().reviewStage(), nullValue());
    assertThat("Expected legacy review stage to be retained in history.",
        persisted.getStatus().history().stream()
            .filter(s -> LEGACY_STAGE.equals(s.reviewStage()))
            .toList(), hasSize(1));
  }

  @Test
  void shouldNotSetReviewStageWhenStartingReview() throws MethodArgumentNotValidException {
    configureAdmin();
    LtftFormDto dto = LtftFormDto.builder()
        .traineeTisId(TRAINEE_ID)
        .name("test form")
        .programmeMembership(LtftFormDto.ProgrammeMembershipDto.builder()
            .id(PM_UUID)
            .designatedBodyCode(DBC)
            .build())
        .build();
    LtftFormDto draft = service.createLtftForm(dto).orElseThrow();
    LtftFormDto submitted = service.submitLtftForm(draft.id(), null).orElseThrow();

    LtftFormDto underReview = service.startReview(submitted.id()).orElseThrow();

    StatusInfoDto current = underReview.status().current();
    assertThat("Unexpected state.", current.state(), is(LifecycleState.UNDER_REVIEW));
    assertThat("Unexpected self-assigned admin email.", current.assignedAdmin().email(),
        is(ADMIN_EMAIL));
    assertThat("Unexpected review stage.", current.reviewStage(), nullValue());

    LtftForm persisted = template.findById(underReview.id(), LtftForm.class);
    assertThat("Unexpected persisted review stage.",
        persisted.getStatus().current().reviewStage(), nullValue());
  }

  @Test
  void shouldHideLegacyReviewStageInCurrentStatusButKeepItInHistory()
      throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    LtftFormDto detail = service.getAdminLtftDetail(formId).orElseThrow();

    assertThat("Unexpected current review stage.",
        detail.status().current().reviewStage(), nullValue());
    assertThat("Expected legacy review stage to be visible in history.",
        detail.status().history().stream()
            .filter(s -> LEGACY_STAGE.equals(s.reviewStage()))
            .toList(), hasSize(1));
  }

  @ParameterizedTest
  @EnumSource(value = LifecycleState.class, names = {"APPROVED", "REJECTED"})
  void shouldAllowTerminalTransitionFromLegacyReviewStageAndClearIt(LifecycleState targetState)
      throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    // Provide a reason; required for REJECTED, harmless for APPROVED.
    LftfStatusInfoDetailDto detail = new LftfStatusInfoDetailDto("reason", null);
    Optional<LtftFormDto> result = service.updateStatusAsAdmin(formId, targetState, detail);

    assertThat("Unexpected result presence.", result.isPresent(), is(true));
    StatusInfoDto current = result.get().status().current();
    assertThat("Unexpected state.", current.state(), is(targetState));
    assertThat("Unexpected review stage.", current.reviewStage(), nullValue());
    assertLegacyReviewStageClearedButRetainedInHistory(formId);
  }

  @Test
  void shouldAllowAdminUnsubmitFromLegacyReviewStageAndClearIt()
      throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    LftfStatusInfoDetailDto detail = new LftfStatusInfoDetailDto("reason", null);
    Optional<LtftFormDto> result = service.updateStatusAsAdmin(formId, LifecycleState.UNSUBMITTED,
        detail);

    assertThat("Unexpected result presence.", result.isPresent(), is(true));
    assertThat("Unexpected state.", result.get().status().current().state(),
        is(LifecycleState.UNSUBMITTED));
    assertLegacyReviewStageClearedButRetainedInHistory(formId);
  }

  @Test
  void shouldAllowTraineeWithdrawFromLegacyReviewStageAndClearIt()
      throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    LftfStatusInfoDetailDto detail = new LftfStatusInfoDetailDto("reason", null);
    Optional<LtftFormDto> result = service.withdrawLtftForm(formId, detail);

    assertThat("Unexpected result presence.", result.isPresent(), is(true));
    assertThat("Unexpected state.", result.get().status().current().state(),
        is(LifecycleState.WITHDRAWN));
    assertLegacyReviewStageClearedButRetainedInHistory(formId);
  }

  @Test
  void shouldClearLegacyReviewStageWhenAssigningAdmin() throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    PersonDto newAdmin = new PersonDto("Other Admin", "other.admin@test.com", null);
    Optional<LtftFormDto> result = service.assignAdmin(formId, newAdmin);

    assertThat("Unexpected result presence.", result.isPresent(), is(true));
    StatusInfoDto current = result.get().status().current();
    assertThat("Unexpected state.", current.state(), is(LifecycleState.UNDER_REVIEW));
    assertThat("Unexpected assigned admin.", current.assignedAdmin().email(),
        is("other.admin@test.com"));
    assertThat("Unexpected review stage.", current.reviewStage(), nullValue());
    assertLegacyReviewStageClearedButRetainedInHistory(formId);
  }

  @Test
  void shouldClearLegacyReviewStageWhenApplyingAdminPatch() throws Exception {
    UUID formId = underReviewFormWithLegacyReviewStage();

    JsonNode patchNode = new ObjectMapper().readTree("""
        [
          {
            "op": "replace",
            "path": "/name",
            "value": "patched form"
          }
        ]
        """);
    FormPatchDto formPatch = new FormPatchDto(JsonPatch.fromJson(patchNode), "reason", "message");

    Optional<LtftFormDto> result = service.applyAdminPatch(formId, formPatch);

    assertThat("Unexpected result presence.", result.isPresent(), is(true));
    StatusInfoDto current = result.get().status().current();
    assertThat("Unexpected name after patch.", result.get().name(), is("patched form"));
    assertThat("Unexpected state.", current.state(), is(LifecycleState.UNDER_REVIEW));
    assertThat("Unexpected review stage.", current.reviewStage(), nullValue());
    assertLegacyReviewStageClearedButRetainedInHistory(formId);
  }

  @Test
  void shouldIgnoreReviewStageFilterInAdminSummaries() throws MethodArgumentNotValidException {
    UUID formId = underReviewFormWithLegacyReviewStage();

    Page<LtftAdminSummaryDto> summaries = service.getAdminLtftSummaries(
        Map.of("reviewStage", "Some Other Stage"), PageRequest.of(0, 10));

    assertThat("Expected the reviewStage filter to be ignored.",
        summaries.getContent().stream().map(LtftAdminSummaryDto::id).toList(),
        hasSize(1));
    assertThat("Unexpected form ID.", summaries.getContent().get(0).id(), is(formId));
  }
}

