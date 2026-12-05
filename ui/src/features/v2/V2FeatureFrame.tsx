import type { ReactNode } from "react";
import "./v2-feature-frame.css";

export function V2FeatureFrame({
  title,
  description,
  showHeading = true,
  children,
}: {
  title?: string;
  description?: string;
  showHeading?: boolean;
  children: ReactNode;
}) {
  return (
    <main className="v2-feature-frame">
      {title && !showHeading && <h1 className="sr-only">{title}</h1>}
      {title && showHeading && (
        <header className="v2-feature-heading">
          <h1>{title}</h1>
          {description && <p>{description}</p>}
        </header>
      )}
      <div className="v2-feature-content">{children}</div>
    </main>
  );
}
