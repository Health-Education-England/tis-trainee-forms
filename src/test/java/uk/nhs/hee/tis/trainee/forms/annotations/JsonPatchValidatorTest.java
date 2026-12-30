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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.ConstraintValidatorContext.ConstraintViolationBuilder;
import java.io.IOException;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class JsonPatchValidatorTest {

  private final ObjectMapper objectMapper = new ObjectMapper();

  private JsonPatchValidator validator;
  private ConstraintValidatorContext context;
  private ConstraintViolationBuilder violationBuilder;

  @BeforeEach
  void setUp() {
    validator = new JsonPatchValidator();
    context = mock(ConstraintValidatorContext.class);
    violationBuilder = mock(ConstraintViolationBuilder.class);
    when(context.buildConstraintViolationWithTemplate(any())).thenReturn(violationBuilder);
  }

  @Test
  void shouldBeValidWhenPatchNull() {
    boolean valid = validator.isValid(null, context);

    assertThat("Unexpected validity.", valid, is(true));
    verifyNoInteractions(context);
  }

  @Test
  void shouldBeValidWhenPatchEmpty() throws IOException {
    boolean valid = validator.isValid(objectMapper.readTree("[]"), context);

    assertThat("Unexpected validity.", valid, is(true));
    verifyNoInteractions(context);
  }

  @Test
  void shouldBeValidWhenAllOperationsValid() throws IOException {
    JsonNode patch = objectMapper.readTree("""
        [
          { "op": "add", "path": "/a", "value": 1 },
          { "op": "remove", "path": "/a" },
          { "op": "replace", "path": "/a", "value": 1 },
          { "op": "move", "from": "/a", "path": "/b" },
          { "op": "copy", "from": "/a", "path": "/b" },
          { "op": "test", "path": "/a", "value": 1 }
        ]
        """);

    boolean valid = validator.isValid(patch, context);

    assertThat("Unexpected validity.", valid, is(true));
    verifyNoInteractions(context);
  }

  static Stream<Arguments> invalidPatches() {
    return Stream.of(
        Arguments.of("""
                { "op": "replace", "path": "/a", "value": 1 }""",
            "Invalid JSON Patch payload (not an array)"),
        Arguments.of("[1]", "Invalid JSON Patch payload (not an object)"),
        Arguments.of("""
                [{ "op": "invalid", "path": "/a", "value": 1 }]""",
            "unknown / unsupported operation invalid"),
        Arguments.of("""
                [{ "path": "/a", "value": 1 }]""",
            "Invalid JSON Patch payload (missing 'op' field)"),
        Arguments.of("""
                [{ "op": "replace", "value": 1 }]""",
            "Invalid JSON Patch payload (missing 'path' field)"),
        Arguments.of("""
                [{ "op": "replace", "path": "/a" }]""",
            "Invalid JSON Patch payload (missing 'value' field)"),
        Arguments.of("""
                [{ "op": "move", "path": "/a" }]""",
            "Invalid JSON Patch payload (missing 'from' field)"),
        Arguments.of("""
                [{ "op": "replace", "path": "a", "value": 1 }]""",
            "Missing leading slash"),
        Arguments.of("""
                [
                  { "op": "replace", "path": "/a", "value": 1 },
                  { "op": "invalid", "path": "/a" }
                ]""",
            "unknown / unsupported operation invalid")
    );
  }

  @ParameterizedTest
  @MethodSource("invalidPatches")
  void shouldBeInvalidWithDetailWhenPatchInvalid(String patchJson, String detail)
      throws IOException {
    boolean valid = validator.isValid(objectMapper.readTree(patchJson), context);

    assertThat("Unexpected validity.", valid, is(false));
    verify(context).disableDefaultConstraintViolation();
    verify(context).buildConstraintViolationWithTemplate(detail);
    verify(violationBuilder).addConstraintViolation();
  }

  @Test
  void shouldEscapeMessageTemplateCharactersInDetail() throws IOException {
    JsonNode patch = objectMapper.readTree("""
        [{ "op": "{a} ${b} \\\\", "path": "/a" }]
        """);

    boolean valid = validator.isValid(patch, context);

    assertThat("Unexpected validity.", valid, is(false));
    verify(context).buildConstraintViolationWithTemplate(
        "unknown / unsupported operation \\{a\\} \\$\\{b\\} \\\\");
  }
}
