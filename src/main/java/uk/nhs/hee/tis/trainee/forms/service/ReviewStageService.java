/*
 * The MIT License (MIT)
 *
 * Copyright 2026 Crown Copyright (Health Education England)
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

import static uk.nhs.hee.tis.trainee.forms.dto.enumeration.LifecycleState.UNDER_REVIEW;
import static uk.nhs.hee.tis.trainee.forms.dto.enumeration.LifecycleState.UNSUBMITTED;
import static uk.nhs.hee.tis.trainee.forms.dto.enumeration.LifecycleState.WITHDRAWN;

import jakarta.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import uk.nhs.hee.tis.trainee.forms.config.ReviewWorkflowProperties;
import uk.nhs.hee.tis.trainee.forms.config.StateStage;
import uk.nhs.hee.tis.trainee.forms.dto.ReviewWorkflowDto;
import uk.nhs.hee.tis.trainee.forms.dto.enumeration.LifecycleState;
import uk.nhs.hee.tis.trainee.forms.model.LtftForm;
import uk.nhs.hee.tis.trainee.forms.model.ReviewStageStatus;

/**
 * A service for managing review stage transitions on LTFT forms.
 *
 * <p>Rules enforced:
 *
 * <ul>
 *   <li>On entering UNDER_REVIEW: set the review stage to the first <em>enabled</em> configured
 *       stage for the form's DBC, or null if no enabled stages are configured.
 *   <li>On leaving UNDER_REVIEW for any reason: clear the review stage to null.
 *   <li>On re-entering UNDER_REVIEW after UNSUBMITTED: restart from the first enabled stage.
 *   <li>Any review stage may UNSUBMIT or WITHDRAW a form.
 *   <li>A disabled review stage may be advanced or exited as if it were enabled.
 *   <li>Advancing always moves to the next <em>enabled</em> stage, skipping disabled ones.
 *   <li>Only the implicit terminal stage (after all enabled stages) may approve or reject a form.
 *   <li>If no enabled stages are configured for a DBC, that DBC is treated as having no review
 *       workflow at all.
 * </ul>
 */
@Slf4j
@Service
public class ReviewStageService {

  /**
   * The label for the implicit terminal review stage that is appended after all configured stages.
   * This stage allows admins to record a reason for completing the final review before
   * transitioning the form to APPROVED or REJECTED.
   */
  static final String TERMINAL_STAGE_LABEL = "Review complete";

  private final ReviewWorkflowProperties reviewWorkflowProperties;

  ReviewStageService(ReviewWorkflowProperties reviewWorkflowProperties) {
    this.reviewWorkflowProperties = reviewWorkflowProperties;
  }

  /**
   * Build the {@link ReviewWorkflowDto} for the given form.
   *
   * <p>The {@code stages} list contains only enabled stages, with one exception: if the form is
   * currently UNDER_REVIEW and its active review stage is disabled (e.g. the stage was disabled
   * after the form entered it), that stage is also included at its correct position. When at least
   * one configured stage is enabled, or the form is currently at a stage in the workflow
   * (in-flight), an implicit terminal "Review complete" stage is appended.
   *
   * <p>The {@code currentStage} field is the zero-based index of the form's current review stage
   * within the returned {@code stages} list, or {@code null} if the form is not UNDER_REVIEW or has
   * no active review stage.
   *
   * @param form The form to inspect.
   * @return The workflow DTO describing the visible stages and the form's current position.
   */
  public ReviewWorkflowDto getWorkflowDto(LtftForm form) {
    List<StateStage> allStages = getConfiguredStages(getDesignatedBodyCode(form));
    String activeLabel = getActiveReviewLabel(form);

    List<String> visibleLabels = buildVisibleLabels(allStages, activeLabel);
    Integer currentPosition =
        activeLabel != null ? indexOfOrNull(visibleLabels, activeLabel) : null;

    return new ReviewWorkflowDto(visibleLabels, currentPosition);
  }

  /**
   * Return the label of the form's active review stage, or {@code null} if the form is not
   * UNDER_REVIEW or has no review stage.
   */
  @Nullable
  private String getActiveReviewLabel(LtftForm form) {
    if (form.getStatus() == null || form.getStatus().current() == null
        || form.getStatus().current().state() != UNDER_REVIEW) {
      return null;
    }
    ReviewStageStatus stage = getCurrentReviewStage(form);
    return stage != null ? stage.label() : null;
  }

  /**
   * Build the list of visible stage labels for the workflow DTO.
   *
   * <p>Includes all enabled stages, plus the {@code activeLabel} stage if it is disabled but
   * current. Appends the terminal "Review complete" stage when the workflow is active (has enabled
   * stages) or the form is genuinely in-flight.
   */
  private List<String> buildVisibleLabels(List<StateStage> allStages,
      @Nullable String activeLabel) {
    List<String> labels = allStages.stream()
        .filter(s -> s.enabled() || s.label().equals(activeLabel))
        .map(StateStage::label)
        .collect(Collectors.toCollection(ArrayList::new));

    boolean anyEnabled = allStages.stream().anyMatch(StateStage::enabled);
    boolean inFlight = activeLabel != null
        && (labels.contains(activeLabel) || TERMINAL_STAGE_LABEL.equals(activeLabel));

    if (anyEnabled || inFlight) {
      labels.add(TERMINAL_STAGE_LABEL);
    }
    return labels;
  }

  /**
   * Return the index of {@code label} in the list, or {@code null} if not found.
   */
  @Nullable
  private Integer indexOfOrNull(List<String> labels, String label) {
    int index = labels.indexOf(label);
    return index >= 0 ? index : null;
  }

  /**
   * Resolve the review stage to apply when transitioning the form to a new lifecycle state.
   *
   * <p>When entering UNDER_REVIEW the first <em>enabled</em> stage for the form's DBC is returned.
   * If no enabled stages are configured (or no workflow exists) {@code null} is returned,
   * indicating the form should behave as if no review workflow is in place.
   *
   * @param form The form being transitioned.
   * @param targetState The lifecycle state being transitioned to.
   * @return The review stage to record, or {@code null} if the stage should be cleared.
   */
  @Nullable
  public ReviewStageStatus resolveReviewStageForTransition(
      LtftForm form, LifecycleState targetState) {
    if (targetState != UNDER_REVIEW) {
      // Leaving UNDER_REVIEW for any reason (APPROVED, REJECTED, UNSUBMITTED, WITHDRAWN) clears
      // stage.
      return null;
    }

    // Entering (or re-entering) UNDER_REVIEW always starts from the first enabled stage.
    String dbc = getDesignatedBodyCode(form);
    List<StateStage> stages = getConfiguredStages(dbc);

    if (stages.isEmpty()) {
      log.debug("No review workflow configured for DBC '{}', setting review stage to null.", dbc);
      return null;
    }

    Optional<ReviewStageStatus> firstEnabled = nextEnabledStageAfter(stages, -1);
    if (firstEnabled.isPresent()) {
      log.debug(
          "Resolving first enabled review stage for DBC '{}': index={}, label='{}'.",
          dbc,
          firstEnabled.get().index(),
          firstEnabled.get().label());
    } else {
      log.debug(
          "No enabled review stages configured for DBC '{}'; setting review stage to null.", dbc);
    }
    return firstEnabled.orElse(null);
  }

  /**
   * Resolve the next {@link ReviewStageStatus} when an admin advances the review of a form.
   *
   * <p>Disabled stages are skipped: the next <em>enabled</em> stage after the current index is
   * returned. If no enabled stage exists after the current index (i.e. the form is at the effective
   * final configured stage), the implicit terminal "Review complete" stage is returned, allowing
   * the admin to record a reason before transitioning to a terminal lifecycle state.
   *
   * <p>If the form is already at the terminal stage, {@link Optional#empty()} is returned to
   * indicate that no further advancement is possible. Transitioning to APPROVED must be performed
   * separately via the normal status-update path.
   *
   * @param form The form whose review is being advanced.
   * @return The next review stage (including the implicit terminal stage), or empty if the form is
   *     already at the terminal stage.
   */
  public Optional<ReviewStageStatus> resolveAdvance(LtftForm form) {
    String dbc = getDesignatedBodyCode(form);
    List<StateStage> stages = getConfiguredStages(dbc);

    ReviewStageStatus current = getCurrentReviewStage(form);
    if (current == null) {
      log.warn(
          "Form {} has a review workflow but no current review stage; cannot advance.",
          form.getId());
      return Optional.empty();
    }

    int currentIndex = current.index();

    // Already at the terminal stage — no further advancement is possible.
    if (TERMINAL_STAGE_LABEL.equals(current.label())) {
      log.debug(
          "Form {} is already at the terminal review stage; no advancement possible.",
          form.getId());
      return Optional.empty();
    }

    int currentAbsoluteIndex = findAbsoluteIndexByLabel(stages, current.label());
    if (currentAbsoluteIndex == -1) {
      log.warn(
          "Form {} has review stage label '{}' which does not match any configured stage for "
              + "DBC '{}'; cannot advance.",
          form.getId(),
          current.label(),
          dbc);
      return Optional.empty();
    }

    Optional<ReviewStageStatus> next = nextEnabledStageAfter(stages, currentAbsoluteIndex);
    if (next.isPresent()) {
      log.debug(
          "Advancing form {} from review stage index {} to {} ('{}').",
          form.getId(),
          currentIndex,
          next.get().index(),
          next.get().label());
      return next;
    }

    // At the effective final configured stage — advance to the implicit terminal stage.
    int enabledCount = (int) stages.stream().filter(StateStage::enabled).count();
    log.debug(
        "Advancing form {} from final configured stage (index {}) to terminal stage.",
        form.getId(),
        currentIndex);
    return Optional.of(new ReviewStageStatus(enabledCount, TERMINAL_STAGE_LABEL));
  }

  /**
   * Determine whether the form's current review stage permits a transition to the given lifecycle
   * state.
   *
   * <p>UNSUBMITTED and WITHDRAWN are always permitted from any review stage. All other lifecycle
   * states (APPROVED, REJECTED) require the form to be at the implicit terminal stage, i.e. past
   * all configured stages.
   *
   * <p>If no <em>enabled</em> workflow is configured for the form's DBC (no stages, or all stages
   * disabled), or the form has no current review stage (e.g. it was submitted after all stages
   * were disabled), the transition is always permitted. This ensures forms that were in-flight at
   * a stage when the entire workflow was disabled are not left unable to be approved/rejected.
   *
   * @param form The form to check.
   * @param targetState The lifecycle state the form is being transitioned to.
   * @return {@code true} if the transition is permitted, {@code false} otherwise.
   */
  public boolean canTransitionToLifecycleState(LtftForm form, LifecycleState targetState) {
    if (targetState == UNSUBMITTED || targetState == WITHDRAWN) {
      return true;
    }

    String dbc = getDesignatedBodyCode(form);
    List<StateStage> stages = getConfiguredStages(dbc);

    if (stages.stream().noneMatch(StateStage::enabled)) {
      log.debug("No enabled review workflow for DBC '{}'; allowing transition of form {} to {}.",
          dbc, form.getId(), targetState);
      return true;
    }

    ReviewStageStatus currentReviewStage = getCurrentReviewStage(form);
    if (currentReviewStage == null) {
      log.debug(
          "Form {} has no review stage; treating as pre-workflow form — allowing transition "
              + "to {}.",
          form.getId(),
          targetState);
      return true;
    }

    // Terminal transitions (APPROVED, REJECTED) are only permitted from the implicit
    // terminal stage, i.e. after all configured review stages have been completed.
    boolean atTerminalStage = TERMINAL_STAGE_LABEL.equals(currentReviewStage.label());
    if (!atTerminalStage) {
      log.warn(
          "Form {} is at review stage index {} but attempted to transition to {}; "
              + "the form must be advanced to the terminal stage first.",
          form.getId(),
          currentReviewStage.index(),
          targetState);
    }
    return atTerminalStage;
  }

  /**
   * Collect the labels of all <em>enabled</em> review stages across the given DBCs.
   *
   * @param dbcs The designated body codes to inspect.
   * @return A deduplicated set of enabled stage labels.
   */
  public Set<String> getEnabledStageLabels(Collection<String> dbcs) {
    return getStageLabels(dbcs, true);
  }

  /**
   * Collect the labels of all <em>disabled</em> review stages across the given DBCs.
   *
   * @param dbcs The designated body codes to inspect.
   * @return A deduplicated set of disabled stage labels.
   */
  public Set<String> getDisabledStageLabels(Collection<String> dbcs) {
    return getStageLabels(dbcs, false);
  }

  /**
   * Collect the labels of all review stages across the given DBCs matching the given
   * enabled/disabled status.
   *
   * @param dbcs The designated body codes to inspect.
   * @param enabled The enabled/disabled status.
   * @return A deduplicated set of matched stage labels.
   */
  private Set<String> getStageLabels(Collection<String> dbcs, boolean enabled) {
    return dbcs.stream()
        .flatMap(dbc -> getConfiguredStages(dbc).stream())
        .filter(stage -> stage.enabled() == enabled)
        .map(StateStage::label)
        .collect(Collectors.toSet());
  }

  /**
   * Return the configured review-workflow stages for the given DBC code, or an empty list if no
   * workflow is configured.
   *
   * @param dbc The designated body code to look up.
   * @return The list of configured stages, never {@code null}.
   */
  private List<StateStage> getConfiguredStages(@Nullable String dbc) {
    if (dbc == null) {
      return List.of();
    }
    List<StateStage> stages = reviewWorkflowProperties.getReviewWorkflows().get(dbc);
    return stages != null ? stages : List.of();
  }

  /**
   * Return the current {@link ReviewStageStatus} for the given form, or {@code null} if the form
   * has no current status.
   *
   * @param form The form to inspect.
   * @return The current review stage, or {@code null}.
   */
  @Nullable
  private ReviewStageStatus getCurrentReviewStage(LtftForm form) {
    if (form.getStatus() == null || form.getStatus().current() == null) {
      return null;
    }
    return form.getStatus().current().reviewStage();
  }

  /**
   * Find the next enabled stage in {@code stages} whose index is strictly greater than {@code
   * fromAbsoluteIndex}.
   *
   * <p>Pass {@code -1} as {@code fromAbsoluteIndex} to find the very first enabled stage.
   *
   * <p>The returned {@link ReviewStageStatus} uses a <em>visible</em> index: the zero-based
   * position among enabled stages only.
   *
   * @param stages The ordered list of configured stages.
   * @param fromAbsoluteIndex The absolute index to start searching <em>after</em> (exclusive).
   * @return The first enabled stage found, or empty if none exists.
   */
  private Optional<ReviewStageStatus> nextEnabledStageAfter(
      List<StateStage> stages, int fromAbsoluteIndex) {
    int enabledCount = 0;
    for (int i = 0; i <= fromAbsoluteIndex && i < stages.size(); i++) {
      if (stages.get(i).enabled()) {
        enabledCount++;
      }
    }
    for (int i = fromAbsoluteIndex + 1; i < stages.size(); i++) {
      if (stages.get(i).enabled()) {
        return Optional.of(new ReviewStageStatus(enabledCount, stages.get(i).label()));
      }
    }
    return Optional.empty();
  }

  /**
   * Find the absolute index of the stage with the given label in the configured stages list.
   *
   * @param stages The ordered list of configured stages.
   * @param label The label to find.
   * @return The absolute index, or {@code -1} if not found.
   */
  private int findAbsoluteIndexByLabel(List<StateStage> stages, String label) {
    for (int i = 0; i < stages.size(); i++) {
      if (stages.get(i).label().equals(label)) {
        return i;
      }
    }
    return -1;
  }

  @Nullable
  private String getDesignatedBodyCode(LtftForm form) {
    if (form.getContent() == null || form.getContent().programmeMembership() == null) {
      return null;
    }
    return form.getContent().programmeMembership().designatedBodyCode();
  }
}
