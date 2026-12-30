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
 *
 */

package uk.nhs.hee.tis.trainee.forms.annotations;

import com.fasterxml.jackson.databind.JsonNode;
import com.flipkart.zjsonpatch.InvalidJsonPatchException;
import com.flipkart.zjsonpatch.JsonPatch;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * A validator for {@link ValidJsonPatch}, checking the structure of every patch operation.
 */
public class JsonPatchValidator implements ConstraintValidator<ValidJsonPatch, JsonNode> {

  /**
   * Check whether the given node is a valid JSON Patch.
   *
   * @param patch The JSON Patch to validate.
   * @param cxt   The context in which the constraint is evaluated.
   * @return True if the patch is null or valid, otherwise false.
   */
  @Override
  public boolean isValid(JsonNode patch, ConstraintValidatorContext cxt) {
    // Let nulls fall through to existing null/non-null validation.
    if (patch == null) {
      return true;
    }

    try {
      JsonPatch.validate(patch);
      return true;
    } catch (InvalidJsonPatchException | IllegalArgumentException e) {
      // Invalid JSON pointers are reported as IllegalArgumentException instead.
      String detail = e.getMessage();

      if (detail != null && !detail.isBlank()) {
        cxt.disableDefaultConstraintViolation();
        // The detail may contain client input, so must not be interpreted as an expression.
        cxt.buildConstraintViolationWithTemplate(escapeMessageTemplate(detail))
            .addConstraintViolation();
      }
      return false;
    }
  }

  /**
   * Escape a literal message so it is not interpreted as a message template expression.
   *
   * @param message The literal message.
   * @return The escaped message template.
   */
  private static String escapeMessageTemplate(String message) {
    return message.replaceAll("([\\\\{}$])", "\\\\$1");
  }
}
