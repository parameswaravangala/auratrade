import type { ReactNode } from "react";
import { Navigate } from "@tanstack/react-router";
import { useMe } from "@/api/queries";
import { Loading } from "@/components/States";

/** An owner's old link opens the same facts in Operations; an account user keeps the simple page. */
export function OwnerInOperations({ panel, children }: { panel: string; children: ReactNode }) {
  const me = useMe();
  if (me.isPending) return <Loading label="Opening" />;
  if (me.data?.role === "OWNER")
    return <Navigate to="/v2/operations" search={{ area: "data", panel }} replace />;
  return children;
}
