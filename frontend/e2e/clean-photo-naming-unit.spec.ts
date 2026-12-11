import { expect, test } from "@playwright/test";

import { cleanedCopyEntity, cleanedCopyFile, cleanedCopyName } from "@/lib/cleanPhotoName";

test("a cleaned copy is named through the naming helper, What Cleaned-Photo, as a .jpg", () => {
  expect(cleanedCopyName({ linkedRecordType: "artisan", recordedAt: "2026-07-01T18:24:00+05:30" })).toBe(
    "FieldRepository_Artisan_2026-07-01_1824_Cleaned-Photo.jpg"
  );
  expect(cleanedCopyName({ linkedRecordType: "questionnaire", createdAt: "2026-07-01T12:54:00Z" })).toBe(
    "FieldRepository_Interview_2026-07-01_1824_Cleaned-Photo.jpg"
  );
  expect(cleanedCopyName({ linkedRecordType: "media", recordedAt: "2026-07-01T18:24:00+05:30" })).toBe(
    "FieldRepository_2026-07-01_1824_Cleaned-Photo.jpg"
  );
});

test("the entity follows the original's record and leaves out what it cannot name", () => {
  expect(cleanedCopyEntity("product")).toBe("Product");
  expect(cleanedCopyEntity("Workshop")).toBe("Workshop");
  expect(cleanedCopyEntity("craft")).toBeNull();
  expect(cleanedCopyEntity(null)).toBeNull();
});

test("the cleaned file is a JPEG carrying that name", () => {
  const file = cleanedCopyFile(new Blob([new Uint8Array([0xff, 0xd8])]), {
    linkedRecordType: "tool",
    recordedAt: "2026-07-01T18:24:00+05:30"
  });
  expect(file.type).toBe("image/jpeg");
  expect(file.name).toBe("FieldRepository_Tool_2026-07-01_1824_Cleaned-Photo.jpg");
});
