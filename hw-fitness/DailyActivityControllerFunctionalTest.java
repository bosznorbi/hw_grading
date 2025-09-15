package hu.nitrowise.hwfitness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import hu.nitrowise.hwfitness.dto.DailyActivityDto;
import hu.nitrowise.hwfitness.dto.LastWeekSummaryDto;
import hu.nitrowise.hwfitness.dto.SummaryDto;
import hu.nitrowise.hwfitness.model.DailyActivity;
import hu.nitrowise.hwfitness.repository.DailyActivityRepository;
import hu.nitrowise.hwfitness.service.DailyActivityServiceImpl;
import hu.nitrowise.hwfitness.util.StatsUtils;

@DisplayName("DailyActivityController — Functional & Style Tests")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DailyActivityControllerFunctionalTest {

    // ---- Endpoints ---------------------------------------------------------
    private static final String BASE = "/api/daily-activities";
    private static final String PATH_GENERATE = BASE + "/generate";
    private static final String PATH_SUMMARY = BASE + "/summary";
    private static final String PATH_LAST_WEEK = BASE + "/last-week";

    @Autowired
    TestRestTemplate rest;

    // Spring Boot 3.4+: use MockitoSpyBean instead of deprecated SpyBean
    @MockitoSpyBean
    DailyActivityRepository repo;

    @Autowired
    PlatformTransactionManager txManager;

    /* ------------------------------ Helpers ------------------------------ */

    private void clearDb() {
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            // One SQL, committed before REST calls:
            repo.deleteAllInBatch();
            // No explicit flush/clear needed; commit will flush.
        });
    }

    private DailyActivity da(LocalDate day, int steps, Double caloriesOrNull) {
        DailyActivity d = new DailyActivity();
        d.setDay(day);
        d.setSteps(steps);

        try {
            Field f = DailyActivity.class.getDeclaredField("calories");
            f.setAccessible(true);
            Class<?> type = f.getType();

            if (caloriesOrNull != null) {
                if (type == int.class) {
                    f.setInt(d, caloriesOrNull.intValue());
                } else if (type == Integer.class) {
                    f.set(d, caloriesOrNull.intValue());
                } else if (type == double.class) {
                    f.setDouble(d, caloriesOrNull);
                } else if (type == Double.class) {
                    f.set(d, caloriesOrNull);
                } else {
                    throw new IllegalStateException("Unsupported calories type: " + type);
                }
            }
        } catch (NoSuchFieldException ignore) {
            // calories field not yet added in starter -> safe to ignore
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        return d;
    }

    private void seedScenarioA() {
        // 7 records inside last 7 days (odd median)
        LocalDate t = LocalDate.now();
        repo.saveAll(List.of(da(t.minusDays(0), 4000, 180.0), da(t.minusDays(1), 6000, 270.0), da(t.minusDays(2), 8000, 360.0), da(t.minusDays(3), 10000, 450.0), da(t.minusDays(4), 12000, 540.0), da(t.minusDays(5), 7000, 315.0), da(t.minusDays(6), 5000, 225.0)));
    }

    private void seedScenarioB() {
        // 6 in-window + 1 out-of-window (10 days ago) → even median
        LocalDate t = LocalDate.now();
        repo.saveAll(List.of(da(t.minusDays(0), 3000, 135.0), da(t.minusDays(1), 6000, 270.0), da(t.minusDays(2), 9000, 405.0), da(t.minusDays(3), 12000, 540.0), da(t.minusDays(4), 15000, 675.0), da(t.minusDays(5), 7500, 337.5), da(t.minusDays(10), 9999, 450.0) // must be ignored by last-week
        ));
    }

    // Reflectively read a field (e.g., "calories") from a DTO if present; otherwise return null.
    private static Double tryGetDoubleField(Object target, String fieldName) {
        if (target == null) return null;
        try {
            Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(target);
            if (v instanceof Number n) return n.doubleValue();
            return null;
        } catch (NoSuchFieldException e) {
            return null; // field not present yet → treat as absent
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /* ============================== Functional ============================== */
    @Nested
    @DisplayName("Functional")
    class Functional {

        /* ------------------------------ Calories ------------------------------ */
        @Nested
        @DisplayName("Calories")
        class CaloriesTests {

            @BeforeEach
            void setup() {
                clearDb();
            }

            @Test
            @DisplayName("Entity has 'calories' field")
            void shouldHaveCaloriesFieldInEntity() {
                boolean present;
                try {
                    DailyActivity.class.getDeclaredField("calories");
                    present = true;
                } catch (NoSuchFieldException e) {
                    present = false;
                }
                assertThat(present).as("Entity DailyActivity should contain a 'calories' field").isTrue();
            }

            @Test
            @DisplayName("DTO has 'calories' field of type Integer")
            void shouldHaveCaloriesFieldInDto() {
                boolean present;
                try {
                    var field = DailyActivityDto.class.getDeclaredField("calories");
                    present = true;

                    assertThat(field.getType()).as("DTO DailyActivityDto 'calories' field should be of type Integer (wrapper)").isIn(int.class, Integer.class);

                } catch (NoSuchFieldException e) {
                    present = false;
                }

                assertThat(present).as("DTO DailyActivityDto should contain a 'calories' field").isTrue();
            }

            @Test
            @DisplayName("DTO contains exactly id, day, steps, calories")
            void dtoShouldContainOnlyExpectedFields() {
                Set<String> expected = Set.of("id", "day", "steps", "calories");
                Set<String> actual = Arrays.stream(DailyActivityDto.class.getDeclaredFields()).map(Field::getName).collect(Collectors.toSet());

                assertThat(actual).as("DailyActivityDto should contain exactly the expected fields").isEqualTo(expected);
            }

            @Test
            @DisplayName("Generate populates calories when field exists")
            void generatePopulatesCaloriesWhenFieldExists() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=10", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                boolean caloriesFieldPresent;
                try {
                    DailyActivityDto.class.getDeclaredField("calories");
                    caloriesFieldPresent = true;
                } catch (NoSuchFieldException e) {
                    caloriesFieldPresent = false;
                }
                assertThat(caloriesFieldPresent).as("Calories field should be present in DailyActivityDto").isTrue();
                assertThat(Arrays.stream(arr).map(dto -> tryGetDoubleField(dto, "calories")).filter(Objects::nonNull).count()).as("Generated DTOs should have calories populated when field exists").isEqualTo(arr.length);
            }
        }

        /* ------------------------------ Generate ------------------------------ */
        @Nested
        @DisplayName("Generate")
        class GenerateTests {

            @BeforeEach
            void setup() {
                clearDb();
            }

            @Test
            @DisplayName("Empty DB returns zeros/nulls for summary and last week")
            void emptyDbReturnsZerosOnSummaryAndLastWeek() {
                ResponseEntity<SummaryDto> sum = rest.getForEntity(PATH_SUMMARY, SummaryDto.class);
                assertThat(sum.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(sum.getBody()).isNotNull();
                assertThat(sum.getBody().getMinSteps()).isZero();
                assertThat(sum.getBody().getMaxSteps()).isZero();
                assertThat(sum.getBody().getAvgSteps()).isZero();

                ResponseEntity<LastWeekSummaryDto> last = rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);
                assertThat(last.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(last.getBody()).isNotNull();
                assertThat(last.getBody().getMedianSteps()).isIn(0.0, null);
                assertThat(last.getBody().getMedianCalories()).isIn(0.0, null);
            }

            @Test
            @DisplayName("Persists and returns the same count")
            void generatePersistsAndReturnsSameCount() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=12", null, DailyActivityDto[].class);
                int returned = Objects.requireNonNull(r.getBody()).length;
                assertThat(repo.count()).isEqualTo(returned);
            }

            @Test
            @DisplayName("Clears database before generating")
            void shouldClearDatabaseBeforeGenerating() {
                ResponseEntity<DailyActivityDto[]> r1 = rest.postForEntity(PATH_GENERATE + "?days=13", null, DailyActivityDto[].class);
                assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.OK);

                ResponseEntity<DailyActivityDto[]> r2 = rest.postForEntity(PATH_GENERATE + "?days=14", null, DailyActivityDto[].class);
                assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.OK);
                int secondSize = Objects.requireNonNull(r2.getBody()).length;

                assertThat(repo.count()).as("DB should contain only the second run's rows").isEqualTo(secondSize);
            }

            @Test
            @DisplayName("Fills ~70% of days (loose bounds)")
            void shouldFillApproximately70PercentOfDays_LooseBounds() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=100", null, DailyActivityDto[].class);
                int n = Objects.requireNonNull(r.getBody()).length;
                assertThat(n).isBetween(50, 90); // avoid flakiness
            }

            @Test
            @DisplayName("Steps stay within [500, 15000]")
            void stepsMustBeWithinInclusiveRange_500_15000() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=40", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                assertThat(arr).isNotEmpty();
                for (DailyActivityDto dto : arr) {
                    assertThat(dto.getSteps()).isBetween(500, 15000); // catches off-by-one
                }
            }

            @Test
            @DisplayName("Calories multiplier in [0.04, 0.05] and varies")
            void caloriesMultiplierBetween_0_04_and_0_05_andNotConstant() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=60", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                assertThat(arr).isNotEmpty();

                double eps = 1e-4; // tolerate tiny rounding/truncation error
                List<Double> multipliers = new ArrayList<>();

                for (DailyActivityDto dto : arr) {
                    Double calories = tryGetDoubleField(dto, "calories");
                    Integer steps = dto.getSteps();
                    if (calories == null || steps == null || steps == 0) continue;

                    double m = calories / steps.doubleValue();
                    assertThat(m).as("multiplier should be in [0.04, 0.05] within ε").isGreaterThanOrEqualTo(0.04 - eps).isLessThanOrEqualTo(0.05 + eps);
                    multipliers.add(m);
                }

                boolean allEqual = multipliers.stream().distinct().count() <= 1;
                assertThat(allEqual).as("Calories multiplier should vary").isFalse();
            }

            @Test
            @DisplayName("Results sorted by newest first")
            void shouldReturnSortedByNewestFirst() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=8", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                assertThat(arr).hasSizeGreaterThan(1);
                for (int i = 1; i < arr.length; i++) {
                    LocalDate prev = arr[i - 1].getDay();
                    LocalDate curr = arr[i].getDay();
                    assertThat(prev).as("Must be sorted newest->oldest").isAfterOrEqualTo(curr);
                }
            }

            @Test
            @DisplayName("Random generator does not use wrong upper bound 15000")
            void randomGeneratorDoesNotUseWrongUpperBound() throws IOException {
                Path serviceFile = Paths.get("src/main/java/hu/nitrowise/hwfitness/service/DailyActivityServiceImpl.java");
                String sourceCode = Files.readString(serviceFile);

                assertThat(sourceCode).as("Service must not call random.nextInt with (500, 15000)").doesNotContain("nextInt(500, 15000)");
            }

            @Test
            @DisplayName("Step distribution is biased around 7,500")
            void biasAround_7500_checkMeanAndHistogram() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=800", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                List<Integer> steps = Arrays.stream(arr).map(DailyActivityDto::getSteps).filter(Objects::nonNull).toList();

                assertThat(steps).isNotEmpty();

                double mean = steps.stream().mapToInt(Integer::intValue).average().orElse(0.0);
                System.out.printf("Mean = %.2f%n", mean);

                long low = steps.stream().filter(s -> s >= 500 && s <= 4_999).count();
                long mid = steps.stream().filter(s -> s >= 5_000 && s <= 10_000).count();
                long high = steps.stream().filter(s -> s >= 10_001 && s <= 15_000).count();

                System.out.printf("Low=%d (%.1f%%), Mid=%d (%.1f%%), High=%d (%.1f%%)%n", low, 100.0 * low / steps.size(), mid, 100.0 * mid / steps.size(), high, 100.0 * high / steps.size());

                assertThat(mean).isCloseTo(7_500, within(1_500.0));
                assertThat(mid).isGreaterThan(low).isGreaterThan(high);

                double midHighRatio = (double) mid / Math.max(1, high);
                System.out.printf("Mid/High ratio = %.3f%n", midHighRatio);
                assertThat(midHighRatio).isGreaterThanOrEqualTo(1.25);

                long center = steps.stream().filter(s -> s >= 6_500 && s <= 8_500).count();
                long shoulder = steps.stream().filter(s -> (s >= 5_500 && s <= 6_500) || (s >= 8_500 && s <= 9_500)).count();
                double ratio = (double) center / Math.max(1, shoulder);
                System.out.printf("Center/Shoulder ratio = %.3f%n", ratio);
                assertThat(ratio).isGreaterThanOrEqualTo(1.2);

                long exact7500 = steps.stream().filter(s -> s == 7_500).count();
                double exactShare = (double) exact7500 / steps.size();
                System.out.printf("Exact 7500 count = %d (%.2f%%)%n", exact7500, exactShare * 100);
                assertThat(exactShare).isLessThan(0.15);

                long distinct = steps.stream().distinct().count();
                System.out.printf("Distinct count = %d (%.1f%% of total)%n", distinct, 100.0 * distinct / steps.size());
                assertThat(distinct).isGreaterThanOrEqualTo((int) (steps.size() * 0.20));
            }
        }

        /* ------------------------------ Last week summary ------------------------------ */
        @Nested
        @DisplayName("Last week summary")
        class LastWeekSummaryTests {

            @BeforeEach
            void setup() {
                clearDb();
            }

            @Test
            @DisplayName("Odd count → median is the middle value")
            void oddCountMedian_7Days() {
                seedScenarioA();
                ResponseEntity<LastWeekSummaryDto> r = rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);
                LastWeekSummaryDto s = Objects.requireNonNull(r.getBody());
                // Steps sorted: 4000, 5000, 6000, 7000, 8000, 10000, 12000 → median = 7000
                assertThat(s.getMedianSteps()).isCloseTo(7000.0, within(1e-9));
                // Calories sorted: 180, 225, 270, 315, 360, 450, 540 → median = 315
                assertThat(s.getMedianCalories()).isCloseTo(315.0, within(1e-9));
            }

            @Test
            @DisplayName("Even count → median is the average of middle two")
            void evenCountMedian_6Days_averageOfMiddleTwo() {
                seedScenarioB();
                ResponseEntity<LastWeekSummaryDto> r = rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);
                LastWeekSummaryDto s = Objects.requireNonNull(r.getBody());
                // Steps in window: 3000, 6000, 7500, 9000, 12000, 15000 → median = (7500+9000)/2 = 8250
                assertThat(s.getMedianSteps()).isCloseTo(8250.0, within(1e-9));
                // Calories in window: 135, 270, 337.5, 405, 540, 675 → median = (337.5+405)/2 = 371.25
                // Note: calories are stored as Integer in the entity, so fractional .5 values may be truncated in DB.
                // The assertion allows a ±0.25 tolerance to accept both 371.25 (ideal) and 371.0 (from truncation).
                assertThat(s.getMedianCalories()).isCloseTo(371.25, within(0.25 + 1e-9));
            }

            @Test
            @DisplayName("Missing days still compute median")
            void missingDaysStillComputeMedian() {
                LocalDate t = LocalDate.now();
                repo.saveAll(List.of(da(t.minusDays(0), 2000, 90.0), da(t.minusDays(3), 8000, 360.0)));
                ResponseEntity<LastWeekSummaryDto> r = rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);
                LastWeekSummaryDto s = Objects.requireNonNull(r.getBody());
                // steps: 2000, 8000 → median = (2000+8000)/2 = 5000
                assertThat(s.getMedianSteps()).isCloseTo(5000.0, within(1e-9));
            }

            @Test
            @DisplayName("Empty window returns 0 or null")
            void emptyWindowReturnsZeroOrNull() {
                ResponseEntity<LastWeekSummaryDto> r = rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);
                LastWeekSummaryDto s = Objects.requireNonNull(r.getBody());
                assertThat(s.getMedianSteps()).isIn(0.0, null);
                assertThat(s.getMedianCalories()).isIn(0.0, null);
            }
        }

        /* ------------------------------ Summary ------------------------------ */
        @Nested
        @DisplayName("Summary")
        class SummaryTests {

            @BeforeEach
            void setup() {
                clearDb();
            }

            @Test
            @DisplayName("Min, max and average are computed correctly")
            void shouldReturnCorrectSummaryValues() throws NoSuchFieldException {
                // Guard: ensure DailyActivity.calories exists
                boolean hasCaloriesField = Arrays.stream(DailyActivity.class.getDeclaredFields())
                        .anyMatch(f -> f.getName().equals("calories"));

                assertThat(hasCaloriesField)
                        .as("DailyActivity must declare a 'calories' field")
                        .isTrue();

                // Guard: ensure DailyActivity.calories is defined as int
                Class<?> caloriesType = DailyActivity.class.getDeclaredField("calories").getType();
                assertThat(caloriesType).as("The 'calories' field in DailyActivity should be of type int").isIn(int.class, Integer.class);

                LocalDate t = LocalDate.now();
                repo.saveAll(List.of(da(t.minusDays(1), 500, 22.5), da(t.minusDays(2), 1000, 45.0), da(t.minusDays(3), 15000, 675.0)));

                ResponseEntity<SummaryDto> r = rest.getForEntity(PATH_SUMMARY, SummaryDto.class);
                SummaryDto s = Objects.requireNonNull(r.getBody());
                assertThat(s.getMinSteps()).isEqualTo(500);
                assertThat(s.getMaxSteps()).isEqualTo(15000);
                assertThat(s.getAvgSteps()).isCloseTo((500 + 1000 + 15000) / 3.0, within(1e-9));
            }

            @Test
            @DisplayName("Empty DB returns zeros")
            void shouldReturnZerosForEmptyDatabase() {
                ResponseEntity<SummaryDto> r = rest.getForEntity(PATH_SUMMARY, SummaryDto.class);
                SummaryDto s = Objects.requireNonNull(r.getBody());
                assertThat(s.getMinSteps()).isZero();
                assertThat(s.getMaxSteps()).isZero();
                assertThat(s.getAvgSteps()).isZero();
            }
        }
    }

    /* ================================ Style ================================ */
    @Nested
    @DisplayName("Style")
    class Style {

        @BeforeEach
        void setup() {
            clearDb();
        }

        /* ------------------------------ Summary ------------------------------ */
        @Nested
        @DisplayName("Summary")
        class StyleSummary {

            @Test
            @DisplayName("Does not use findAll()")
            void summary_shouldNotUseFindAll_failIfUsed() {
                rest.getForEntity(PATH_SUMMARY, SummaryDto.class);

                boolean usedFindAll;
                try {
                    Mockito.verify(repo, Mockito.atLeastOnce()).findAll();
                    usedFindAll = true;
                } catch (Throwable t) {
                    usedFindAll = false;
                }

                assertThat(usedFindAll).as("Using findAll() for summary is junior-style; this test FAILS if findAll was used.").isFalse();
            }

            @Test
            @DisplayName("Has custom @Query in repository")
            void summary_shouldHaveCustomRepositoryQuery_failIfMissing() {
                boolean hasQueryMethod = Arrays.stream(DailyActivityRepository.class.getMethods()).anyMatch(m -> m.isAnnotationPresent(org.springframework.data.jpa.repository.Query.class));
                assertThat(hasQueryMethod).as("Repository should have a custom @Query (constructor projection) for summary.").isTrue();
            }

            @Test
            @DisplayName("Uses single repository call (custom @Query)")
            void summary_usesSingleRepositoryCall_andThatCallIsCustomQuery() {
                Mockito.clearInvocations(repo);

                rest.getForEntity(PATH_SUMMARY, SummaryDto.class);

                var invocations = Mockito.mockingDetails(repo).getInvocations().stream().filter(inv -> !inv.getMethod().getDeclaringClass().equals(Object.class)).toList();

                assertThat(invocations).as("Summary should use exactly one repository call").hasSize(1);

                var m = invocations.getFirst().getMethod();
                assertThat(m.isAnnotationPresent(org.springframework.data.jpa.repository.Query.class)).as("That single call should be a custom @Query (constructor projection)").isTrue();
            }

            @Test
            @DisplayName("Repository uses constructor projection in @Query")
            void repository_usesConstructorProjectionInQuery() throws IOException {
                Path repoSrc = Paths.get("src/main/java/hu/nitrowise/hwfitness/repository/DailyActivityRepository.java");
                assertThat(repoSrc).exists();
                String src = Files.readString(repoSrc);

                assertThat(src).as("Repository should declare a custom @Query with constructor projection into SummaryDto").contains("@Query").containsIgnoringCase("select").containsIgnoringCase("SummaryDto");
            }
        }

        /* ------------------------------ Generate ------------------------------ */
        @Nested
        @DisplayName("Generate")
        class StyleGenerate {

            @Test
            @DisplayName("@Transactional is present on generate")
            void generateShouldBeTransactional() throws Exception {
                Method m = DailyActivityServiceImpl.class.getMethod("generate", int.class);
                boolean transactional = m.isAnnotationPresent(Transactional.class) || DailyActivityServiceImpl.class.isAnnotationPresent(Transactional.class);
                assertThat(transactional).as("generate() should be annotated with @Transactional (method or class-level).").isTrue();
            }

            @Test
            @DisplayName("Resets with exactly one bulk delete call")
            void generate_resetsWithSingleBulkDelete() {
                Mockito.clearInvocations(repo);
                rest.postForEntity(PATH_GENERATE + "?days=12", null, DailyActivityDto[].class);

                int inBatch = 0, all = 0;
                try {
                    Mockito.verify(repo, Mockito.times(1)).deleteAllInBatch();
                    inBatch = 1;
                } catch (Throwable ignore) {
                    // Only one of the two should be called.
                }
                try {
                    Mockito.verify(repo, Mockito.times(1)).deleteAll();
                    all = 1;
                } catch (Throwable ignore) {
                    // Only one of the two should be called.
                }

                assertThat(inBatch + all).as("Should call exactly one of deleteAllInBatch() or deleteAll(), once").isEqualTo(1);
            }

            @Test
            @DisplayName("Distribution shows reasonable variability (not degenerate)")
            void generate_distribution_has_reasonable_variability() {
                ResponseEntity<DailyActivityDto[]> r = rest.postForEntity(PATH_GENERATE + "?days=800", null, DailyActivityDto[].class);
                DailyActivityDto[] arr = Objects.requireNonNull(r.getBody());
                List<Integer> steps = Arrays.stream(arr).map(DailyActivityDto::getSteps).filter(Objects::nonNull).toList();

                assertThat(steps).isNotEmpty();

                // Distinct palette: at least 20% unique values
                long distinct = steps.stream().distinct().count();
                assertThat(distinct).as("Generated steps should not come from a tiny fixed palette.").isGreaterThanOrEqualTo((int) (steps.size() * 0.20));

                // Std dev guard: avoid ultra-tight or extreme-flat distributions.
                // Triangular(500, 7500, 15000) ~ 2960; uniform(500..15000) ~ 4187.
                // Band below is intentionally wide to avoid punishing valid solutions.
                double mean = steps.stream().mapToInt(Integer::intValue).average().orElse(0.0);
                double variance = steps.stream().mapToDouble(s -> (s - mean) * (s - mean)).sum() / steps.size();
                double stddev = Math.sqrt(variance);

                assertThat(stddev).as("Standard deviation should indicate a moderate spread around 7,500.").isBetween(600.0, 5_000.0);
            }
        }

        /* ------------------------------ Calories ------------------------------ */
        @Nested
        @DisplayName("Calories")
        class StyleCalories {

            @Test
            @DisplayName("Liquibase has '002' changeset file")
            void liquibaseHas002ChangesetFile() throws IOException {
                Path changesDir = Paths.get("src/main/resources/db/changelog/changes");
                boolean found = false;
                if (Files.exists(changesDir)) {
                    try (var stream = Files.list(changesDir)) {
                        found = stream.map(p -> p.getFileName().toString()).anyMatch(name -> name.matches("(?i)0*2.*\\.(ya?ml|xml|json)"));
                    }
                }
                assertThat(found).as("There should be a new Liquibase changeset starting with '002'.").isTrue();
            }
        }

        /* ------------------------------ Last week summary ------------------------------ */
        @Nested
        @DisplayName("Last week summary")
        class StyleLastWeekSummary {

            @Test
            @DisplayName("Uses single repository call")
            void lastWeekSummary_usesSingleRepositoryCall() {
                clearDb();
                Mockito.clearInvocations(repo);

                rest.getForEntity(PATH_LAST_WEEK, LastWeekSummaryDto.class);

                var invocations = Mockito.mockingDetails(repo).getInvocations().stream().filter(inv -> !inv.getMethod().getDeclaringClass().equals(Object.class)).toList();

                assertThat(invocations).as("Last week summary should use exactly one repository call").hasSize(1);
            }

            @Test
            @DisplayName("StatsUtils exposes only median (no avg/min/max)")
            void statsUtilsHasOnlyMedian_NoAvgMinMax() {
                Set<String> names = Arrays.stream(StatsUtils.class.getDeclaredMethods()).map(Method::getName).collect(Collectors.toSet());
                assertThat(names).contains("median").doesNotContain("average", "avg", "min", "max");
            }
        }

        /* ------------------------------ Other ------------------------------ */
        @Nested
        @DisplayName("Other")
        class StyleOther {

            @Test
            @DisplayName("ServiceImpl has at least one static final constant")
            void serviceImplHasAtLeastOneStaticFinalConstant() {
                boolean found = Arrays.stream(DailyActivityServiceImpl.class.getDeclaredFields()).anyMatch(f -> {
                    int m = f.getModifiers();
                    return Modifier.isStatic(m) && Modifier.isFinal(m);
                });

                assertThat(found).as("DailyActivityServiceImpl should declare at least one static final constant (any visibility).").isTrue();
            }

            @Test
            @DisplayName("ServiceImpl uses logging at least once")
            void serviceImplUsesLoggingAtLeastOnce() throws IOException {
                Path impl = Paths.get("src/main/java/hu/nitrowise/hwfitness/service/DailyActivityServiceImpl.java");
                assertThat(impl).as("ServiceImpl source must exist for logging check").exists();

                String src = Files.readString(impl);
                assertThat(src).as("ServiceImpl should use logging (log.info/debug/warn/error) at least once.").contains("log.");
            }

            @Test
            @DisplayName("ServiceImpl avoids field injection (prefers constructor injection)")
            void serviceImpl_avoidsFieldInjection() {
                boolean hasFieldAutowired = Arrays.stream(DailyActivityServiceImpl.class.getDeclaredFields()).anyMatch(f -> f.isAnnotationPresent(org.springframework.beans.factory.annotation.Autowired.class));
                assertThat(hasFieldAutowired).as("Avoid field injection; prefer constructor injection").isFalse();
            }

            @Test
            @DisplayName("ServiceImpl has private helper methods")
            void serviceImplHasPrivateHelpers() {
                long privateCount = Arrays.stream(DailyActivityServiceImpl.class.getDeclaredMethods()).filter(md -> Modifier.isPrivate(md.getModifiers())).count();
                assertThat(privateCount).as("ServiceImpl should contain at least one private helper method (clean code).").isGreaterThan(0);
            }
        }
    }
}
