import { ResolverPanel } from "@/features/command-center/ResolverPanel";
import { V2FeatureFrame } from "./V2FeatureFrame";

export function V2ResolvePage({ query }: { query: string }) {
  return (
    <V2FeatureFrame
      title="Company and symbol lookup"
      description="Resolve a company name to an instrument with an explicit match result. Ambiguous matches remain unselected."
    >
      <ResolverPanel key={query} initial={query} stockPage="v2" />
    </V2FeatureFrame>
  );
}
