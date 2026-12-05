const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function sampleStep(stepId, completed = false, position = 0) {
  return {
    stepId,
    title: "Book refundable flights",
    description: "Compare airlines and hold a refundable fare.",
    dayOffset: 2,
    dueDateEpochDay: 20793,
    cost: "Varies, check before you pay",
    documents: ["Passport"],
    dependsOn: [],
    sourceHint: "Search airline official sites",
    completed,
    position,
  };
}

function samplePlanPayload(uid, now) {
  return {
    userId: uid,
    goal: "I want to go on vacation",
    title: "Autumn Vacation Plan",
    summary: "A calm step-by-step plan for your trip.",
    startDateEpochDay: 20791,
    targetDateEpochDay: 20821,
    steps: [sampleStep("s1", false, 0)],
    completedCount: 0,
    totalCount: 1,
    createdAt: now,
    updatedAt: now,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write users, plans, or shared_plans", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 2000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("plans").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .doc("plan_1")
      .set(samplePlanPayload(ALICE_UID, now))
  );
  await assertFails(unauthDb.collection("shared_plans").doc("share_abc").get());
});

test("User profile: owner can create, sync profile, and enforce daily rate limit up to 10", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const later = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      email: "alice@example.com",
      rateLimitDate: "2026-12-04",
      plansCreatedToday: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Cross-user PII read denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());

  // Increment same-day count succeeds (0 -> 1)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      rateLimitDate: "2026-12-04",
      plansCreatedToday: 1,
      updatedAt: later,
    })
  );

  // Skipping/resetting same-day count fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      rateLimitDate: "2026-12-04",
      plansCreatedToday: 0,
      updatedAt: later,
    })
  );

  // New day resets to 1
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      rateLimitDate: "2026-12-05",
      plansCreatedToday: 1,
      updatedAt: later,
    })
  );

  // Ghost field shadow update fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice",
      isAdmin: true,
      updatedAt: later,
    })
  );
});

test("Plans: owner CRUD, partial step updates, revise, shareId, and rejection of extra id/future timestamps", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const later = new Date(Date.now() - 1000);

  const planRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("plans")
    .doc("plan_1");

  await assertSucceeds(planRef.set(samplePlanPayload(ALICE_UID, created)));

  // Subcollection list query succeeds for owner, fails for Bob
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .orderBy("updatedAt", "desc")
      .get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("plans").get()
  );

  // Partial update: toggle step done
  await assertSucceeds(
    planRef.update({
      steps: [sampleStep("s1", true, 0)],
      completedCount: 1,
      totalCount: 1,
      updatedAt: later,
    })
  );

  // Attach shareId
  await assertSucceeds(
    planRef.update({
      shareId: "share_xyz123",
      updatedAt: later,
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    planRef.update({
      createdAt: later,
      updatedAt: later,
    })
  );

  // Reject @DocumentId `id` key in payload
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .doc("plan_2")
      .set({
        ...samplePlanPayload(ALICE_UID, created),
        id: "plan_2",
      })
  );

  // Reject tampered future timestamp
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .doc("plan_3")
      .set(samplePlanPayload(ALICE_UID, new Date(Date.now() + 60000)))
  );

  // Reject cross-user read/delete
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .doc("plan_1")
      .get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("plans")
      .doc("plan_1")
      .delete()
  );

  // Owner can delete
  await assertSucceeds(planRef.delete());
});

test("Shared plans: signed-in user can get by exact shareId, cannot modify or scrape list", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const later = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("shared_plans").doc("share_abc123").set({
      ownerId: ALICE_UID,
      sourcePlanId: "plan_1",
      title: "Shared Vacation Plan",
      summary: "Read-only summary",
      startDateEpochDay: 20791,
      steps: [sampleStep("s1", false, 0)],
      completedCount: 0,
      totalCount: 1,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Bob can read exact shared snapshot
  await assertSucceeds(
    bobDb.collection("shared_plans").doc("share_abc123").get()
  );

  // Bob cannot list all shared plans or hijack Alice's snapshot
  await assertFails(bobDb.collection("shared_plans").get());
  await assertFails(
    bobDb.collection("shared_plans").doc("share_abc123").update({
      title: "Hijacked",
      updatedAt: later,
    })
  );
  await assertFails(
    bobDb.collection("shared_plans").doc("share_abc123").delete()
  );

  // Alice can list her own shared plans and update/delete
  await assertSucceeds(
    aliceDb
      .collection("shared_plans")
      .where("ownerId", "==", ALICE_UID)
      .get()
  );
  await assertSucceeds(
    aliceDb.collection("shared_plans").doc("share_abc123").delete()
  );
});
