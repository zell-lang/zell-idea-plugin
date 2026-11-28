// This is a generated file. Not intended for manual editing.
package org.zell.idea.psi.impl;

import java.util.List;
import org.jetbrains.annotations.*;
import com.intellij.lang.ASTNode;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.util.PsiTreeUtil;
import static org.zell.idea.psi.ZellTypes.*;
import com.intellij.extapi.psi.ASTWrapperPsiElement;
import org.zell.idea.psi.*;

public class ZellStructLiteralImpl extends ASTWrapperPsiElement implements ZellStructLiteral {

  public ZellStructLiteralImpl(@NotNull ASTNode node) {
    super(node);
  }

  public void accept(@NotNull ZellVisitor visitor) {
    visitor.visitStructLiteral(this);
  }

  @Override
  public void accept(@NotNull PsiElementVisitor visitor) {
    if (visitor instanceof ZellVisitor) accept((ZellVisitor)visitor);
    else super.accept(visitor);
  }

  @Override
  @Nullable
  public ZellGenericArgs getGenericArgs() {
    return PsiTreeUtil.getChildOfType(this, ZellGenericArgs.class);
  }

  @Override
  @NotNull
  public List<ZellLiteralElem> getLiteralElemList() {
    return PsiTreeUtil.getChildrenOfTypeAsList(this, ZellLiteralElem.class);
  }

  @Override
  @NotNull
  public ZellQualifiedName getQualifiedName() {
    return notNullChild(PsiTreeUtil.getChildOfType(this, ZellQualifiedName.class));
  }

}
