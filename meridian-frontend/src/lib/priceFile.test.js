import { describe, expect, it } from "vitest";
import { readPriceFile } from "./priceFile";

describe("reading a price file", () => {
  it("prefers the adjusted close, and puts newest-first files the right way round", () => {
    const file = readPriceFile("\uFEFFDate,Open,Close,Adj Close\r\n2025-01-03,1,200,100\r\n2025-01-02,1,198,99\r\n");
    expect(file).toEqual({ prices: [{ date: "2025-01-02", close: 99 }, { date: "2025-01-03", close: 100 }], column: "Adj Close", skipped: 0 });
  });

  it("reads quoted thousands, currency signs and other separators", () => {
    expect(readPriceFile('Date,Close/Last\n01/31/2025,"$1,234.50"').prices).toEqual([{ date: "2025-01-31", close: 1234.5 }]);
    expect(readPriceFile("date;price\n31.01.2025;12.5").prices).toEqual([{ date: "2025-01-31", close: 12.5 }]);
  });

  it("refuses dates that could be read two ways rather than guessing", () => {
    expect(() => readPriceFile("Date,Close\n03/04/2025,10\n04/04/2025,11")).toThrow(/two ways/);
  });

  it("counts the rows it could not use", () => {
    const file = readPriceFile("Date,Close\n2025-01-02,10\n2025-01-03,null\n2025-02-30,11\n2025-01-06,\n2025-01-07,-4");
    expect(file.prices).toHaveLength(1);
    expect(file.skipped).toBe(4);
  });

  it("explains a file it cannot use", () => {
    expect(() => readPriceFile("")).toThrow(/Date/);
    expect(() => readPriceFile("Name,Amount\nrent,900")).toThrow(/Close/);
    expect(() => readPriceFile("Date,Close\nsoon,lots")).toThrow(/No row/);
    expect(() => readPriceFile("Date,Close\n2025-01-02,10\n2025-01-02,90")).toThrow(/more than once/);
  });
});
