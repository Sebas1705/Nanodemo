plugins {
    alias(libs.plugins.buildlogic.data)
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.domain.models)

    // On-device vision tasks (object detector, image classifier, face detector, image embedder). Same
    // provider and 1.0.0 line as tasks-text in data:embeddings.
    implementation(libs.mediapipe.tasks.vision)
}
