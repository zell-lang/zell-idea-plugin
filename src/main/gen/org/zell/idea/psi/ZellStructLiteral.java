// This is a generated file. Not intended for manual editing.
package org.zell.idea.psi;

import java.util.List;
import org.jetbrains.annotations.*;
import com.intellij.psi.PsiElement;

public interface ZellStructLiteral extends PsiElement {

  @Nullable
  ZellGenericArgs getGenericArgs();

  @NotNull
  List<ZellLiteralElem> getLiteralElemList();

  @NotNull
  ZellQualifiedName getQualifiedName();

}
