plugins { id("com.google.devtools.ksp") }   // generates AiModule_Kest
description = "Kest AI: chat models (Anthropic, OpenAI-compatible), tool calling, agents, embeddings and a vector store"
dependencies { api(project(":core")) }
