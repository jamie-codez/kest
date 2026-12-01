"use client";
import { Component, useEffect, type ReactNode } from "react";
import { DocsProvider, useDocs } from "./provider";
import { Shell } from "./chrome";
import { ErrorPage, GuidePage, LoadingPage, MissingPage, ModelPage, OperationPage, Overview, TagPage } from "./pages";
import { hrefOf, useRoute } from "@/lib/route";

export function DocsApp() {
  return (
    <DocsProvider>
      <Content />
    </DocsProvider>
  );
}

function Content() {
  const { load, config } = useDocs();
  const route = useRoute();
  const key = hrefOf(route);

  // A new page starts at the top, the way a document does.
  useEffect(() => {
    window.scrollTo({ top: 0 });
  }, [key]);

  let page: ReactNode;
  if (load.status === "loading") page = <LoadingPage />;
  else if (load.status === "error") page = <ErrorPage error={load.error} base={config.base} />;
  else
    switch (route.kind) {
      case "home":
        page = <Overview />;
        break;
      case "guide":
        page = <GuidePage index={route.index} />;
        break;
      case "tag":
        page = <TagPage name={route.name} />;
        break;
      case "op":
        page = <OperationPage id={route.id} />;
        break;
      case "model":
        page = <ModelPage name={route.name} />;
        break;
      default:
        page = <MissingPage />;
    }

  return (
    <Shell>
      <Boundary>{page}</Boundary>
    </Shell>
  );
}

/** A render error in one page shows a message and a reload button, rather than a blank screen. */
class Boundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  componentDidCatch(error: unknown) {
    console.error("API reference: this page failed to render", error);
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return (
      <div className="mx-auto w-full max-w-[52rem] px-5 py-12 sm:px-8 lg:px-12">
        <h1 className="text-2xl font-semibold tracking-tight">This page could not be shown</h1>
        <p className="mt-3 text-muted-foreground">Something on it failed. Reload the page, or pick another item from the navigation.</p>
        <button type="button" onClick={() => window.location.reload()} className="mt-6 rounded-lg border px-3 py-1.5 text-sm font-medium hover:bg-muted">
          Reload
        </button>
      </div>
    );
  }
}
