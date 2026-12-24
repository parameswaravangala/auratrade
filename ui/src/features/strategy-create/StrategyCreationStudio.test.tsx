import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, expect, it } from "vitest";
import { StrategyCreationStudio } from "./StrategyCreationStudio";

beforeEach(() => {
  localStorage.clear();
});

it("brings a saved draft back and says when it no longer matches", async () => {
  const user = userEvent.setup();
  const first = render(<StrategyCreationStudio />);
  const name = screen.getByLabelText("Strategy name");
  await user.clear(name);
  await user.type(name, "My steel idea");
  await user.click(screen.getByRole("button", { name: /save local draft/i }));
  expect(screen.getByRole("status")).toHaveTextContent("saved in this browser");
  await user.type(name, " 2");
  expect(screen.queryByRole("status")).not.toBeInTheDocument();
  first.unmount();

  render(<StrategyCreationStudio />);
  expect(screen.getByLabelText("Strategy name")).toHaveValue("My steel idea");
});

it("starts afresh when the kept draft cannot be read", () => {
  localStorage.setItem("auratrade.strategy.draft", '{"name":1}');
  render(<StrategyCreationStudio />);
  expect(screen.getByLabelText("Strategy name")).toHaveValue("New NIFTY 500 swing strategy");
});
