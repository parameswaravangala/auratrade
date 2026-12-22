import { ResolverPanel } from "@/features/command-center/ResolverPanel";
import { V2FeatureFrame } from "./V2FeatureFrame";

export function V2ResolvePage({ query }: { query: string }) {
  return (
    <V2FeatureFrame
      title="Company and symbol lookup"
      description="Search by company or ticker. Check the name and series before opening a stock."
    >
      <ResolverPanel key={query} initial={query} stockPage="v2" />
    </V2FeatureFrame>
  );
}
